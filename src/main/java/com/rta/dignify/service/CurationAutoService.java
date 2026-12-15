package com.rta.dignify.service;

import com.rta.dignify.domain.ScheduledPush;
import com.rta.dignify.domain.Track;
import com.rta.dignify.repository.ScheduledPushRepository;
import com.rta.dignify.repository.TrackRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.*;
import java.time.temporal.TemporalAdjusters;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/// 주간 큐레이션(특집) 자동화. 목요일에 초안을 만들어 금요일 18:05(한국) 예약 푸시로 걸어 둔다.
/// 발송 때 `ScheduledPushService.runDue`가 세트를 이 곡들로 바꾸고 `type=curation`으로 보낸다.
/// 그 사이 어드민 [취소]로 막을 수 있다(디스코드로 미리보기가 간다).
///
/// 선곡: 지난 7일 실유저 하입이 많은 곡(시드 계정 제외) 상위 3곡을 기준 곡으로, 무드 벡터가 가까운 곡으로 채운다.
/// 최근 4주 세트에 들어갔던 곡은 빼서 매주 같은 곡이 안 나오게 한다.
@RequiredArgsConstructor
@Slf4j
@Service
public class CurationAutoService {
    public static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final int SIZE = 8;
    static final int PER_ARTIST = 2;
    static final LocalTime SEND_TIME = LocalTime.of(18, 5);
    // ponytail: 하입이 적은 주는 7일 → 30일로 넓힌다. 그래도 0이면 그 주는 건너뛴다(디스코드로 알림).
    static final List<Duration> WINDOWS = List.of(Duration.ofDays(7), Duration.ofDays(30));

    private final JdbcTemplate jdbcTemplate;
    private final MoodRecommender moodRecommender;
    private final TrackRepository trackRepository;
    private final ScheduledPushRepository scheduledPushRepository;
    private final Clock clock;

    /// 예약을 만들면 그 행, 이미 대기 중이거나 기준 곡이 없으면 빈 값(사유는 skipped).
    public record Draft(ScheduledPush push, List<Track> tracks, String skipped) {}

    public Draft draft() {
        if (scheduledPushRepository.existsByStatusAndTrackIdsIsNotNull(ScheduledPush.Status.PENDING)) {
            return new Draft(null, List.of(), "대기 중인 자동 큐레이션 예약이 이미 있다");
        }
        Set<Long> recent = recentSetTrackIds();
        List<Long> seeds = List.of();
        for (Duration window : WINDOWS) {
            seeds = popular(clock.instant().minus(window)).stream().filter(id -> !recent.contains(id))
                    .limit(MoodRecommender.SEEDS).toList();
            if (!seeds.isEmpty()) break;
        }
        if (seeds.isEmpty()) {
            return new Draft(null, List.of(), "기준 곡 없음(30일 하입 0)");
        }
        // 기준 곡(인기곡) 먼저, 이어서 비슷한 곡. similarTo는 지금 걸린 세트 곡을 이미 뺀다.
        List<Long> ranked = Stream.concat(seeds.stream(),
                moodRecommender.similarTo(seeds, null, SIZE * 6).stream().filter(id -> !recent.contains(id)))
                .distinct().toList();
        Map<Long, Track> tracks = trackRepository.findAllById(ranked).stream()
                .collect(Collectors.toMap(Track::getId, Function.identity()));
        List<Long> picks = WeeklyPickService.capPerArtist(ranked, id -> artistKey(tracks.get(id)), PER_ARTIST, SIZE);

        String seedName = tracks.get(seeds.get(0)).displayTrackName(Locale.KOREAN);
        ScheduledPush push = scheduledPushRepository.save(ScheduledPush.curation(
                "이번 주 특집이 나왔어요",
                "요즘 많이 듣는 「" + seedName + "」 같은 노래 " + picks.size() + "곡을 모았어요",
                "「" + seedName + "」 좋아한다면",
                picks, nextSendAt()));
        log.info("[curation-auto] seeds={} picks={} sendAt={}", seeds, picks, push.getSendAt());
        return new Draft(push, picks.stream().map(tracks::get).toList(), null);
    }

    /// 실유저(시드 계정·탈퇴 제외)가 since 이후 하입한 곡, 하입한 사람 수 순. 벡터 없는 곡은 기준 곡이 될 수 없다.
    List<Long> popular(Instant since) {
        return jdbcTemplate.queryForList("SELECT uht.track_id FROM users_hype_tracks uht "
                + "JOIN users u ON u.user_id = uht.user_id "
                + "JOIN track_vectors v ON v.track_id = uht.track_id AND v.is_active IS TRUE "
                + "WHERE u.deleted_at IS NULL AND u.email NOT LIKE '" + SeedPickService.SEED_EMAIL + "' AND uht.created_at >= ? "
                + "GROUP BY uht.track_id ORDER BY count(DISTINCT uht.user_id) DESC, max(uht.created_at) DESC, uht.track_id LIMIT 30",
                Long.class, Timestamp.from(since));
    }

    private Set<Long> recentSetTrackIds() {
        return new HashSet<>(jdbcTemplate.queryForList("SELECT DISTINCT (jsonb_array_elements_text(track_ids))::bigint FROM curation_sets "
                + "WHERE published_at >= ?", Long.class, Timestamp.from(clock.instant().minus(Duration.ofDays(28)))));
    }

    /// 다음 금요일 18:05(한국). 지금이 금요일 18:05 이후면 그다음 주.
    Instant nextSendAt() {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(KST));
        ZonedDateTime at = now.with(TemporalAdjusters.nextOrSame(DayOfWeek.FRIDAY)).with(SEND_TIME).truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        return (at.isAfter(now) ? at : at.plusWeeks(1)).toInstant();
    }

    private static String artistKey(Track t) {
        if (t == null) return null;
        return t.getArtistId() != null ? "id:" + t.getArtistId() : "name:" + t.getArtistName();
    }
}
