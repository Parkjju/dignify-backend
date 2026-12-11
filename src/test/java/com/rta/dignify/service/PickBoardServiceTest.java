package com.rta.dignify.service;

import com.rta.dignify.domain.*;
import com.rta.dignify.dto.pick.PickCard;
import com.rta.dignify.dto.pick.PickCardPage;
import com.rta.dignify.dto.pick.PickCreate;
import com.rta.dignify.dto.pick.PickDetail;
import com.rta.dignify.dto.pick.PickHome;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/// Picks 1.4.0 메인·전체보기·상세 규칙(`TODO.md` P1-d). 예외 케이스는 PickServiceTest와 같은 이유로 테스트 끝에 둔다.
@SpringBootTest
@Transactional
class PickBoardServiceTest {

    @Autowired GenreRepository genreRepository;
    @Autowired UserRepository userRepository;
    @Autowired TrackRepository trackRepository;
    @Autowired PickRepository pickRepository;
    @Autowired PickTrackRepository pickTrackRepository;
    @Autowired PickReactionRepository pickReactionRepository;
    @Autowired UserHypeTrackRepository userHypeTrackRepository;
    @Autowired CurationSetRepository curationSetRepository;
    @Autowired WeeklyPickRepository weeklyPickRepository;
    @Autowired PickBoardService pickBoardService;
    @Autowired PickService pickService;

    Genre rock, jazz;
    User viewer, author, fan;
    Track liked;
    Pick pTrack, pArtist, pGenre, pNone, pMine;
    List<CurationSet> editors = new ArrayList<>();
    WeeklyPick weekly;
    int seq;

    @BeforeEach
    void setUp() {
        LocaleContextHolder.setLocale(Locale.KOREAN);
        rock = genreRepository.save(Genre.create("Rock", "락"));
        jazz = genreRepository.save(Genre.create("Jazz", "재즈"));
        viewer = userRepository.save(User.create("viewer@dignify.app", "viewer"));
        author = userRepository.save(User.create("author@dignify.app", "author"));
        fan = userRepository.save(User.create("fan@dignify.app", "fan"));

        liked = track("A1", rock);
        userHypeTrackRepository.save(UserHypeTrack.create(viewer, liked));

        pTrack = pick(author, liked);                 // 곡 겹침
        pArtist = pick(author, track("A1", jazz));    // 아티스트 겹침
        pGenre = pick(author, track("B", rock));      // 장르만
        pNone = pick(author, track("C", jazz));       // 아무것도
        pMine = pick(viewer, liked);                  // 내 픽 — 1번에서 빠진다

        Instant base = Instant.now().minus(30, ChronoUnit.DAYS);
        for (int i = 0; i < 4; i++) {
            editors.add(curationSetRepository.save(CurationSet.create("세트" + i, List.of(track("E" + i, rock).getId()), base.plus(i, ChronoUnit.DAYS))));
        }
        weekly = weeklyPickRepository.save(WeeklyPick.create(viewer, liked, List.of(track("W", jazz).getId()), LocalDate.now(), UUID.randomUUID().toString()));
    }

    private Track track(String artist, Genre genre) {
        int i = seq++;
        return trackRepository.save(Track.create("ext-" + i, artist, "Album " + i, "Track " + i,
                "https://p/" + i, "https://v/" + i, "https://art/" + i, Instant.now(), genre, "KR", "ITUNES"));
    }

    private Pick pick(User owner, Track... tracks) {
        Pick p = pickRepository.save(Pick.create(owner, "픽" + seq, false));
        for (int i = 0; i < tracks.length; i++) pickTrackRepository.save(PickTrack.create(p, tracks[i], i));
        return p;
    }

    private static List<String> keys(List<PickCard> cards) {
        return cards.stream().map(c -> c.kind() + ":" + c.id()).toList();
    }

    private String u(Pick p) { return "user:" + p.getId(); }
    private String e(int i) { return "editor:" + editors.get(i).getId(); }

    @Test
    @DisplayName("메인 1번 = 주간 → 에디터 최신 3 → 곡·아티스트·장르 순 → 나머지 에디터, 내 픽 제외. 2번은 1번을 뺀 최신순")
    void homeOrder() {
        PickHome home = pickBoardService.home(viewer.getId());

        assertThat(keys(home.match())).containsExactly(
                "weekly:" + weekly.getId(), e(3), e(2), e(1),
                u(pTrack), u(pArtist), u(pGenre), u(pNone), e(0));
        assertThat(home.match()).extracting(PickCard::reason).containsExactly(
                "weekly", "editor", "editor", "editor", "track", "artist", "genre", "none", "editor");
        assertThat(keys(home.latest())).containsExactly(u(pMine));

        PickCard editor = home.match().get(1);
        assertThat(editor.nickname()).isNull();
        assertThat(editor.title()).isEqualTo("세트3");
        assertThat(home.match().getFirst().title()).isNull();   // 주간 카드 제목은 앱이 만든다
    }

    @Test
    @DisplayName("게스트는 주간이 없고 유저 픽은 🔥순. 10개 넘으면 같은 순서를 바퀴(round)로 반복한다")
    void guestFireOrderAndRepeat() {
        pickReactionRepository.save(PickReaction.create(pNone, fan, "🔥"));
        pickReactionRepository.save(PickReaction.create(pNone, viewer, "🔥"));
        pickReactionRepository.save(PickReaction.create(pGenre, fan, "🔥"));

        List<PickCard> match = pickBoardService.home(null).match();
        assertThat(keys(match).subList(0, 5)).containsExactly(e(3), e(2), e(1), u(pNone), u(pGenre));
        assertThat(match.get(3).reason()).isEqualTo("fire");
        assertThat(match.get(3).fireCount()).isEqualTo(2);

        // 후보 9 → 10개 이하라 한 번만
        PickCardPage once = pickBoardService.matchPage(null, null);
        assertThat(once.items()).hasSize(9).allMatch(c -> c.round() == 0);
        assertThat(once.nextCursor()).isNull();

        // 3개 더 → 12. 두 번째 페이지는 10·11번째 뒤 처음으로 돌아간다
        for (int i = 0; i < 3; i++) pick(author, track("X" + i, jazz));
        List<String> order = keys(pickBoardService.matchPage(null, null).items());
        PickCardPage second = pickBoardService.matchPage(null, "1");
        assertThat(order).hasSize(10);
        assertThat(second.items()).extracting(PickCard::round).containsExactly(0, 0, 1, 1, 1, 1, 1, 1, 1, 1);
        assertThat(keys(second.items()).subList(2, 10)).isEqualTo(order.subList(0, 8));
        assertThat(second.nextCursor()).isEqualTo("2");
    }

    @Test
    @DisplayName("2번 전체보기는 최신순 커서, 1번 제외 규칙이 없다")
    void latestPage() {
        PickCardPage page = pickBoardService.latestPage(viewer.getId(), null);
        assertThat(keys(page.items())).containsExactly(u(pMine), u(pNone), u(pGenre), u(pArtist), u(pTrack));
        assertThat(page.nextCursor()).isNull();
        assertThat(page.items().getFirst().isMine()).isTrue();
    }

    @Test
    @DisplayName("장르는 개수 내림차순 최대 2, 동수면 앞 곡 장르 먼저. 상세는 전부")
    void genres() {
        Genre pop = genreRepository.save(Genre.create("Pop", "팝"));
        Pick mixed = pick(author, track("G", jazz), track("G", pop), track("G", pop), track("G", rock));

        PickDetail detail = pickBoardService.detail(viewer.getId(), "user", mixed.getId());
        assertThat(detail.pick().genres()).containsExactly("팝", "재즈");
        assertThat(detail.genres()).containsExactly("팝", "재즈", "락");
        assertThat(detail.pick().trackCount()).isEqualTo(4);
        assertThat(detail.pick().coverUrl()).isEqualTo(detail.tracks().getFirst().artworkUrl());
    }

    @Test
    @DisplayName("다른 픽: 유저 = 같은 유저의 다른 픽 최신순, 에디터 = 다른 세트, 주간 = 내 지난 주간 추천")
    void others() {
        PickDetail detail = pickBoardService.detail(viewer.getId(), "user", pTrack.getId());
        assertThat(detail.otherCount()).isEqualTo(3);
        assertThat(keys(pickBoardService.othersPage(viewer.getId(), "user", pTrack.getId(), null).items()))
                .containsExactly(u(pNone), u(pGenre), u(pArtist));

        assertThat(keys(pickBoardService.othersPage(null, "editor", editors.get(3).getId(), null).items()))
                .containsExactly(e(2), e(1), e(0));
        assertThat(pickBoardService.detail(viewer.getId(), "weekly", weekly.getId()).otherCount()).isZero();
    }

    @Test
    @DisplayName("한 줄 소개: 저장되고, 100자·줄바꿈 3개를 넘으면 막는다")
    void description() {
        pickService.createPick(author.getId(), new PickCreate(null, List.of(liked.getId()), " 비 오는 날\n퇴근길 ", null, null));
        Pick saved = pickRepository.findActiveByUserId(author.getId()).getFirst();
        assertThat(saved.getDescription()).isEqualTo("비 오는 날\n퇴근길");

        assertThatThrownBy(() -> PickService.validatedDescription("a\nb\nc\nd\ne"))
                .extracting(ex -> ((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.PICK_DESCRIPTION_INVALID);
        assertThatThrownBy(() -> PickService.validatedDescription("가".repeat(101)))
                .extracting(ex -> ((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.PICK_DESCRIPTION_INVALID);
        assertThat(PickService.validatedDescription("a\nb\nc\nd")).isEqualTo("a\nb\nc\nd");
    }

    @Test
    @DisplayName("남의 주간 추천은 없는 픽으로 답한다")
    void weeklyIsPrivate() {
        assertThatThrownBy(() -> pickBoardService.detail(author.getId(), "weekly", weekly.getId()))
                .extracting(ex -> ((BusinessException) ex).getErrorCode()).isEqualTo(ErrorCode.PICK_DOES_NOT_EXIST);
        assertThatThrownBy(() -> pickBoardService.detail(null, "weekly", weekly.getId()))
                .isInstanceOf(BusinessException.class);
    }
}
