package com.rta.dignify.service;

import com.rta.dignify.client.itunes.ITunesAPIClient;
import com.rta.dignify.domain.*;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.global.config.ClockConfig;
import com.rta.dignify.global.config.JpaAuditingConfig;
import com.rta.dignify.repository.PushLogRepository;
import com.rta.dignify.repository.UserDeviceTokenRepository;
import com.rta.dignify.service.cron.CronBatchService;
import com.rta.dignify.service.cron.KoEnrichmentBatchService;
import com.rta.dignify.service.cron.TrackSaveService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// 재방문 푸시 2종(신곡 알림·주간 추천)과 광고성 동의. 발송 자체(APNs/FCM)는 테스트 환경에 빈이 없어 빼고,
/// 누구에게 무엇을 보낼지 정하는 쪽만 본다.
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({JpaAuditingConfig.class, ClockConfig.class, MoodRecommender.class, NewReleaseService.class, WeeklyPickService.class, CurationAutoService.class, TestAccountService.class,
        UserService.class, ITunesAPIClient.class, CronBatchService.class, GenreService.class, TrackSaveService.class, KoEnrichmentBatchService.class})
class RevisitPushTest {
    @Autowired TestEntityManager em;
    @Autowired NewReleaseService newReleaseService;
    @Autowired WeeklyPickService weeklyPickService;
    @Autowired CurationAutoService curationAutoService;
    @Autowired TestAccountService testAccountService;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @Autowired MoodRecommender moodRecommender;
    @Autowired UserService userService;
    @Autowired UserDeviceTokenRepository tokenRepository;
    @Autowired PushLogRepository pushLogRepository;

    Genre genre;
    User user;
    int seq;

    @BeforeEach
    void setUp() {
        genre = em.persistAndFlush(Genre.create("Rock", "락"));
        user = em.persistAndFlush(User.create("a@test.com", "digger"));
    }

    private Track track(long artistId, String name, Instant released) {
        Track t = Track.create("ext-" + (++seq), "Artist " + artistId, "Album", name, "p", "v", "a", released, genre, "US", "ITUNES");
        ReflectionTestUtils.setField(t, "artistId", artistId);
        return em.persistAndFlush(t);
    }

    private void createdAt(Track t, Instant at) {
        em.getEntityManager().createNativeQuery("UPDATE tracks SET created_at = ?1 WHERE track_id = ?2")
                .setParameter(1, at).setParameter(2, t.getId()).executeUpdate();
    }

    private void vector(Track t, double angle) {
        String cols = IntStream.range(0, MoodRecommender.DIMS).mapToObj(d -> "v" + d).collect(Collectors.joining(","));
        String vals = IntStream.range(0, MoodRecommender.DIMS)
                .mapToObj(d -> d == 0 ? String.valueOf(Math.cos(angle)) : d == 1 ? String.valueOf(Math.sin(angle)) : "0")
                .collect(Collectors.joining(","));
        em.getEntityManager().createNativeQuery("INSERT INTO track_vectors (track_id, genre_id, is_active," + cols + ") VALUES ("
                + t.getId() + "," + genre.getId() + ",true," + vals + ")").executeUpdate();
    }

    @Test
    @DisplayName("신곡 — 재발매·같은 실행 안의 같은 곡·발매 7일 밖은 알림에서 빠진다")
    void newReleaseFiltering() {
        Instant now = Instant.now();
        Instant since = now.minus(Duration.ofHours(1));
        Track old = track(1, "Song", now.minus(Duration.ofDays(400)));
        createdAt(old, now.minus(Duration.ofDays(30)));
        track(1, "Song (Remastered 2026)", now.minus(Duration.ofDays(1)));     // 재발매
        Track fresh = track(1, "Fresh", now.minus(Duration.ofDays(2)));
        track(1, "Fresh - Deluxe Edition", now.minus(Duration.ofDays(2)));     // 같은 실행 안의 같은 곡
        track(2, "Stale", now.minus(Duration.ofDays(10)));                     // 발매 7일 밖
        em.clear();

        assertThat(newReleaseService.newReleasesSince(since, Instant.now())).extracting(Track::getId).containsExactly(fresh.getId());
    }

    @Test
    @DisplayName("신곡 — 발매일 판정: 미래(선주문)와 7일 밖은 아니다")
    void recentRelease() {
        Instant now = Instant.parse("2026-10-29T00:00:00Z");
        assertThat(NewReleaseService.isRecentRelease("2026-10-25T07:00:00Z", now)).isTrue();
        assertThat(NewReleaseService.isRecentRelease("2026-11-01T07:00:00Z", now)).isFalse();
        assertThat(NewReleaseService.isRecentRelease("2026-10-10T07:00:00Z", now)).isFalse();
        assertThat(NewReleaseService.isRecentRelease(null, now)).isFalse();
    }

    @Test
    @DisplayName("신곡 — 오늘 pm 이력이 있으면 pm 재실행은 아무것도 안 한다")
    void pmRerunSkipped() throws Exception {
        track(1, "Fresh", Instant.now().minus(Duration.ofDays(1)));
        assertThat(newReleaseService.run(PushVariant.Slot.PM).newReleases()).isEqualTo(1);

        pushLogRepository.saveAndFlush(PushLog.start("new_release_pm", "new_release", "t", "b", null, null, false));
        assertThat(newReleaseService.run(PushVariant.Slot.PM).newReleases()).isZero();
    }

    @Test
    @DisplayName("신곡 피드 — 좋아요한 아티스트의 안 들은 신곡만, 동의와 무관")
    void newReleaseFeed() {
        Track liked = track(1, "Old Hit", Instant.now().minus(Duration.ofDays(500)));
        createdAt(liked, Instant.now().minus(Duration.ofDays(60)));
        em.persistAndFlush(UserHypeTrack.create(user, liked));
        Track fresh = track(1, "New One", Instant.now().minus(Duration.ofDays(1)));
        Track heard = track(1, "Heard", Instant.now().minus(Duration.ofDays(1)));
        em.persistAndFlush(ListenedTrack.create(user, heard));
        track(2, "Someone Else", Instant.now().minus(Duration.ofDays(1)));
        em.clear();

        assertThat(user.getAdPushConsent()).isFalse();
        assertThat(newReleaseService.feedTrackIds(user.getId())).containsExactly(fresh.getId());
        assertThat(newReleaseService.feedTrackIds(null)).isEmpty();
    }

    @Test
    @DisplayName("similarTo — 들은 곡·하입 곡을 빼고, 평소 피드의 진행 위치(feed_state)를 안 바꾼다")
    void similarToKeepsFeedState() {
        FeedState state = new FeedState(List.of(999L), List.of(999L), 0.5, List.of());
        user.updateFeedState(state);
        em.persistAndFlush(user);
        Track seed = track(1, "Seed", Instant.now());
        vector(seed, 0);
        em.persistAndFlush(UserHypeTrack.create(user, seed));
        List<Track> others = IntStream.range(1, 6).mapToObj(i -> track(10 + i, "T" + i, Instant.now())).toList();
        for (int i = 0; i < others.size(); i++) vector(others.get(i), 0.4 + i * 0.3);
        em.persistAndFlush(ListenedTrack.create(user, others.get(0)));
        em.clear();

        List<Long> ids = moodRecommender.similarTo(List.of(seed.getId()), user.getId(), 3);

        assertThat(ids).containsExactly(others.get(1).getId(), others.get(2).getId(), others.get(3).getId());
        em.clear();
        assertThat(em.find(User.class, user.getId()).getFeedState()).isEqualTo(state);
        // 게스트도 된다(제외 없이 정렬만).
        assertThat(moodRecommender.similarTo(List.of(seed.getId()), null, 2)).hasSize(2);
    }

    @Test
    @DisplayName("주간 추천 — 기준 곡은 최근 3곡·이미 쓴 곡을 빼고, 후보가 없으면 대기, 같은 주엔 한 번")
    void weeklyPickSeedAndUnique() {
        List<Track> hyped = IntStream.range(0, 4).mapToObj(i -> track(i + 1, "H" + i, Instant.now())).toList();
        for (int i = 0; i < hyped.size(); i++) {
            vector(hyped.get(i), i * 0.05);
            em.persistAndFlush(UserHypeTrack.create(user, hyped.get(i)));
        }
        IntStream.range(0, 8).forEach(i -> vector(track(100 + i / 3, "R" + i, Instant.now()), 1.0 + i * 0.1));
        em.clear();

        // 4곡 중 최근 3곡은 평소 피드의 시드라 빠지고 가장 오래된 하나만 남는다.
        assertThat(weeklyPickService.seedCandidate(user.getId())).contains(hyped.get(0).getId());

        LocalDate week = LocalDate.of(2026, 10, 26);
        WeeklyPick pick = weeklyPickService.pick(user.getId(), week, "push-1").orElseThrow();
        assertThat(pick.getSeedTrack().getId()).isEqualTo(hyped.get(0).getId());
        assertThat(pick.getTrackIds()).hasSize(5).doesNotContainAnyElementsOf(hyped.stream().map(Track::getId).toList());

        assertThat(weeklyPickService.pick(user.getId(), week, "push-2")).isEmpty();               // 같은 주
        assertThat(weeklyPickService.pick(user.getId(), week.plusWeeks(1), "push-3")).isEmpty();  // 후보 소진 → 대기
    }

    @Test
    @DisplayName("주간 추천 — 유사도 순서를 지키며 아티스트당 2곡, 5곡까지")
    void capPerArtist() {
        Map<Long, String> artist = Map.of(1L, "a", 2L, "a", 3L, "a", 4L, "b", 5L, "c", 6L, "c", 7L, "c", 8L, "d");
        assertThat(WeeklyPickService.capPerArtist(List.of(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L), artist::get, 2, 5))
                .containsExactly(1L, 2L, 4L, 5L, 6L);
    }

    @Test
    @DisplayName("주간 추천 대상 — 좋아요 4곡 이상 + 광고성 동의 + 그룹 일치")
    void weeklyTargets() {
        IntStream.range(0, 4).forEach(i -> em.persistAndFlush(UserHypeTrack.create(user, track(i + 1, "H" + i, Instant.now()))));
        PushVariant group = PushVariant.of(user.getId());
        assertThat(weeklyPickService.targets(group)).isEmpty();   // 동의 전

        user.changeAdPushConsent(true, Instant.now());
        em.persistAndFlush(user);
        assertThat(weeklyPickService.targets(group)).containsExactly(user.getId());
        assertThat(weeklyPickService.targets(group == PushVariant.A ? PushVariant.B : PushVariant.A)).isEmpty();
    }

    @Test
    @DisplayName("광고성 발송 대상은 동의한 유저의 기기뿐 / 수신거부는 기기 토큰만으로 동의를 거둔다")
    void consentFilterAndOptOut() {
        User other = em.persistAndFlush(User.create("b@test.com", "other"));
        em.persistAndFlush(UserDeviceToken.create(user, "tok-a", "production", null, "Asia/Seoul", 30));
        em.persistAndFlush(UserDeviceToken.create(other, "tok-b", "production", null, "Asia/Seoul", 30));
        userService.changeAdPushConsent(user.getId(), true);
        em.flush();
        em.clear();

        assertThat(tokenRepository.findAdConsented()).extracting(UserDeviceToken::getToken).containsExactly("tok-a");

        var response = userService.optOutByDeviceToken("tok-a");
        em.flush();
        em.clear();
        assertThat(response.adPush()).isFalse();
        assertThat(response.processedAt()).isNotNull();
        assertThat(tokenRepository.findAdConsented()).isEmpty();
    }

    @Test
    @DisplayName("야간 동의 — 광고성 없이 켜면 409, 광고성을 끄면 야간도 꺼진다, 미응답은 null 유지")
    void nightConsent() {
        assertThatThrownBy(() -> userService.changeAdPushNightConsent(user.getId(), true))
                .isInstanceOf(com.rta.dignify.global.exception.BusinessException.class);

        userService.changeAdPushConsent(user.getId(), false);
        assertThat(userService.getUserProfile(user.getId()).adPushNightConsent()).isNull();

        userService.changeAdPushConsent(user.getId(), true);
        var night = userService.changeAdPushNightConsent(user.getId(), true);
        assertThat(night.nightPush()).isTrue();
        assertThat(night.processedAt()).isNotNull();

        userService.changeAdPushConsent(user.getId(), false);
        var profile = userService.getUserProfile(user.getId());
        assertThat(profile.adPushConsentAt()).isNotNull();
        assertThat(profile.adPushNightConsent()).isFalse();
    }

    @Test
    @DisplayName("어드민 초기화 — 동의·야간 응답을 지워 미응답(adPushConsentAt null)으로 되돌린다")
    void resetAdConsent() {
        userService.changeAdPushConsent(user.getId(), true);
        userService.changeAdPushNightConsent(user.getId(), true);
        user.resetAdPushConsent();
        var profile = userService.getUserProfile(user.getId());
        assertThat(profile.adPushConsent()).isFalse();
        assertThat(profile.adPushConsentAt()).isNull();
        assertThat(profile.adPushNightConsent()).isNull();
        assertThat(profile.adPushNightConsentAt()).isNull();
        assertThat(AdminService.adConsentLabel(user)).isEqualTo("미응답");
    }

    @Test
    @DisplayName("자동 큐레이션 — 실유저 인기곡이 맨 앞, 시드 계정 하입·최근 세트 곡은 빠지고 아티스트당 2곡, 금 18:05 예약, 재실행은 건너뜀")
    void curationDraft() {
        Track popular = track(1, "P", Instant.now());
        vector(popular, 0.0);
        Track seedOnly = track(2, "S", Instant.now());          // 시드 계정만 하입 — 기준 곡이 되면 안 된다
        vector(seedOnly, 1.5);
        Track usedLastWeek = track(3, "U", Instant.now());      // 가장 가깝지만 최근 세트에 있었다(0.95 이상은 같은 녹음으로 빠지므로 그 밖)
        vector(usedLastWeek, 0.33);
        List<Track> near = IntStream.range(0, 12).mapToObj(i -> track(10 + i / 3, "N" + i, Instant.now())).toList(); // 아티스트당 3곡
        for (int i = 0; i < near.size(); i++) vector(near.get(i), 0.35 + i * 0.03);
        em.persistAndFlush(UserHypeTrack.create(user, popular));
        em.persistAndFlush(UserHypeTrack.create(em.persistAndFlush(User.create("b@test.com", "b")), popular));
        for (int i = 0; i < 3; i++)
            em.persistAndFlush(UserHypeTrack.create(em.persistAndFlush(User.create("seed" + i + "@dignify.local", "seed" + i)), seedOnly));
        em.persistAndFlush(CurationSet.create("지난주", List.of(usedLastWeek.getId()), Instant.now().minus(Duration.ofDays(7))));

        CurationAutoService.Draft d = curationAutoService.draft();

        List<Long> ids = d.push().getTrackIds();
        assertThat(ids.get(0)).isEqualTo(popular.getId());
        assertThat(ids).doesNotContain(usedLastWeek.getId(), seedOnly.getId()).hasSize(CurationAutoService.SIZE);
        assertThat(ids).filteredOn(id -> near.subList(0, 3).stream().anyMatch(t -> t.getId().equals(id))).hasSize(2);
        assertThat(d.push().getType()).isEqualTo("curation");
        java.time.ZonedDateTime at = d.push().getSendAt().atZone(CurationAutoService.KST);
        assertThat(at.getDayOfWeek()).isEqualTo(java.time.DayOfWeek.FRIDAY);
        assertThat(at.toLocalTime()).isEqualTo(java.time.LocalTime.of(18, 5));

        assertThat(curationAutoService.draft().push()).isNull();
    }

    @Test
    @DisplayName("자동 큐레이션 초안 — 불러오기·곡/문구 고치기, 없는 곡·발송 5분 전 수정은 막는다")
    void curationDraftRevise() {
        Track a = track(1, "A", Instant.now()), b = track(2, "B", Instant.now());
        com.rta.dignify.domain.ScheduledPush p = em.persistAndFlush(com.rta.dignify.domain.ScheduledPush.curation(
                "제목", "본문", "세트", List.of(a.getId()), Instant.now().plus(Duration.ofDays(1))));

        CurationAutoService.DraftView v = curationAutoService.pendingDraft().orElseThrow();
        assertThat(v.tracks()).extracting(com.rta.dignify.dto.feed.FeedItem::trackId).containsExactly(a.getId());

        v = curationAutoService.reviseDraft(p.getId(), "새 세트", "새 제목", "새 본문", List.of(b.getId(), a.getId()));
        assertThat(v.tracks()).extracting(com.rta.dignify.dto.feed.FeedItem::trackId).containsExactly(b.getId(), a.getId());
        assertThat(v.setTitle()).isEqualTo("새 세트");

        assertThatThrownBy(() -> curationAutoService.reviseDraft(p.getId(), "s", "t", "b", List.of(999_999L)))
                .isInstanceOf(com.rta.dignify.global.exception.BusinessException.class);

        com.rta.dignify.domain.ScheduledPush soon = em.persistAndFlush(com.rta.dignify.domain.ScheduledPush.curation(
                "t", "b", "s", List.of(a.getId()), Instant.now().plus(Duration.ofMinutes(3))));
        assertThatThrownBy(() -> curationAutoService.reviseDraft(soon.getId(), "s", "t", "b", List.of(a.getId())))
                .isInstanceOf(com.rta.dignify.global.exception.BusinessException.class);
    }

    private long n(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    @Test
    @DisplayName("테스트 계정 — 끄면 원래 테이블에서 빠지고 켜면 같은 행이 돌아온다, 테스트 계정이 아니면 거부")
    void testAccountToggle() {
        User other = em.persistAndFlush(User.create("o@test.com", "other"));
        Track t1 = track(1, "A", Instant.now()), t2 = track(2, "B", Instant.now());
        long h1 = em.persistAndFlush(UserHypeTrack.create(user, t1)).getId();
        long h2 = em.persistAndFlush(UserHypeTrack.create(user, t2)).getId();
        long otherHype = em.persistAndFlush(UserHypeTrack.create(other, t1)).getId();
        Pick mine = em.persistAndFlush(Pick.create(user, "my pick", false));
        em.persistAndFlush(PickTrack.create(mine, t1, 0));
        em.persistAndFlush(PickReaction.create(mine, other, "🔥"));
        em.persistAndFlush(Report.create(mine, other, ReportReason.OTHER, null));
        em.clear();
        long uid = user.getId();

        // 테스트 계정 표시 전: 조회·조작 모두 거부
        assertThatThrownBy(() -> testAccountService.data(uid))
                .isInstanceOf(BusinessException.class).extracting("errorCode").isEqualTo(ErrorCode.NOT_TEST_ACCOUNT);
        assertThatThrownBy(() -> testAccountService.toggle(other.getId(), "hype", List.of(otherHype), false, "t"))
                .extracting("errorCode").isEqualTo(ErrorCode.NOT_TEST_ACCOUNT);
        testAccountService.mark(uid, true, "t");

        // 남의 행 id는 못 건드린다
        assertThat(testAccountService.toggle(uid, "hype", List.of(otherHype), false, "t").changed()).isZero();

        // 좋아요 전체 끄기 → 0개, 피드 위치 초기화
        jdbc.update("UPDATE users SET feed_state = '{}'::jsonb WHERE user_id = ?", uid);
        assertThat(testAccountService.toggle(uid, "hype", List.of(h1, h2), false, "t").changed()).isEqualTo(2);
        assertThat(n("SELECT count(*) FROM users_hype_tracks WHERE user_id = ?", uid)).isZero();
        assertThat(n("SELECT count(*) FROM users WHERE user_id = ? AND feed_state IS NULL", uid)).isEqualTo(1);
        assertThat(testAccountService.data(uid).get("hype")).extracting(TestAccountService.Item::on).containsExactly(false, false);

        // 끈 사이에 다시 좋아요 → 켤 때 그 곡은 건너뛴다
        jdbc.update("INSERT INTO users_hype_tracks (user_id, track_id, is_seed, created_at, updated_at) VALUES (?, ?, false, now(), now())", uid, t1.getId());
        TestAccountService.Result on = testAccountService.toggle(uid, "hype", List.of(h1, h2), true, "t");
        assertThat(on.changed()).isEqualTo(1);
        assertThat(on.skipped()).isEqualTo(1);
        assertThat(n("SELECT count(*) FROM users_hype_tracks WHERE user_id = ?", uid)).isEqualTo(2);
        assertThat(n("SELECT count(*) FROM test_archive WHERE user_id = ?", uid)).isZero();

        // 픽 끄기 → 딸린 곡·남의 🔥·신고까지 빠진다(CASCADE로 사라지지 않고 보관), 켜면 다 돌아온다
        testAccountService.toggle(uid, "pick", List.of(mine.getId()), false, "t");
        assertThat(n("SELECT count(*) FROM picks WHERE pick_id = ?", mine.getId())).isZero();
        assertThat(n("SELECT count(*) FROM pick_reactions WHERE pick_id = ?", mine.getId())).isZero();
        assertThat(testAccountService.data(uid).get("pick").getFirst().label()).isEqualTo("my pick · 1곡 · 🔥1");
        // 보관 중이면 테스트 계정 해제 불가
        assertThatThrownBy(() -> testAccountService.mark(uid, false, "t"))
                .extracting("errorCode").isEqualTo(ErrorCode.TEST_ARCHIVE_NOT_EMPTY);
        testAccountService.toggle(uid, "pick", List.of(mine.getId()), true, "t");
        assertThat(n("SELECT count(*) FROM pick_tracks WHERE pick_id = ?", mine.getId())).isEqualTo(1);
        assertThat(n("SELECT count(*) FROM pick_reactions WHERE pick_id = ?", mine.getId())).isEqualTo(1);
        assertThat(n("SELECT count(*) FROM reports WHERE pick_id = ?", mine.getId())).isEqualTo(1);

        // 온보딩 끄기 → false, 앱에서 다시 마치면 켜진 상태로 보인다
        jdbc.update("UPDATE users SET is_onboarding_complete = true WHERE user_id = ?", uid);
        testAccountService.toggle(uid, "onboarding", null, false, "t");
        assertThat(n("SELECT count(*) FROM users WHERE user_id = ? AND NOT is_onboarding_complete", uid)).isEqualTo(1);
        assertThat(testAccountService.data(uid).get("onboarding").getFirst().on()).isFalse();
        jdbc.update("UPDATE users SET is_onboarding_complete = true WHERE user_id = ?", uid);
        assertThat(testAccountService.data(uid).get("onboarding").getFirst().on()).isTrue();

        // 닉네임 끄기 → 자동 닉네임, 켜기 → 원래 이름
        testAccountService.toggle(uid, "nickname", null, false, "t");
        assertThat(jdbc.queryForObject("SELECT nickname FROM users WHERE user_id = ?", String.class, uid)).startsWith("digger_");
        testAccountService.toggle(uid, "nickname", null, true, "t");
        assertThat(jdbc.queryForObject("SELECT nickname FROM users WHERE user_id = ?", String.class, uid)).isEqualTo("digger");

        // 탈퇴 정리
        testAccountService.toggle(uid, "hype", List.of(h2), false, "t");
        testAccountService.purge(uid);
        assertThat(n("SELECT count(*) FROM test_archive WHERE user_id = ?", uid)).isZero();
    }
}
