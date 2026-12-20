package com.rta.dignify.repository;

import com.rta.dignify.domain.*;
import com.rta.dignify.global.config.JpaAuditingConfig;
import com.rta.dignify.dto.itunes.ItunesItem;
import com.rta.dignify.service.GenreService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(JpaAuditingConfig.class)
public class TrackRepositoryTest {
    @Autowired
    TestEntityManager entityManager;

    @Autowired
    TrackRepository trackRepository;

    @Test
    @DisplayName("트랙 오프셋 / 리밋 조회")
    void getTracksWithLimitAndOffsetTest() {
        Genre rockGenre = Genre.create("Rock", "락");
        entityManager.persistAndFlush(rockGenre);

        Instant releaseDate = Instant.now();

        List<Track> rockTracks = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            Track rockTrack = Track.create("rock-" + i, "Rock Artist " + i, "Rock Album " + i, "Rock Track " + i,
                    "https://example.com/preview/rock" + i + ".mp3", "https://example.com/track/rock" + i,
                    "https://example.com/art/rock" + i + ".jpg", releaseDate, rockGenre, "US", "ITUNES");
            entityManager.persistAndFlush(rockTrack);
            rockTracks.add(rockTrack);
        }
        User user = User.create("test@gmail.com", "nickname");
        entityManager.persistAndFlush(user);

        UserGenre userWithRockGenre = UserGenre.create(user, rockGenre);
        entityManager.persistAndFlush(userWithRockGenre);

        // 동일 seed로 순서가 안정적이므로 offset 페이징이 겹치지 않는지 검증(순서 자체는 seed 셔플이라 비결정적)
        List<Track> result1 = trackRepository.findRandomTracksExceptHyped(user.getId(), 3, 0, 0);
        assertThat(result1).hasSize(3);

        List<Track> result2 = trackRepository.findRandomTracksExceptHyped(user.getId(), 3, 3, 0);
        assertThat(result2).hasSize(3);

        List<Long> combined = Stream.concat(result1.stream(), result2.stream()).map(Track::getId).toList();
        assertThat(combined).doesNotHaveDuplicates().hasSize(6);
    }

    @Test
    @DisplayName("isActive 트랙 테스트")
    void getOnlyActivatedTracks() {
        Genre rockGenre = Genre.create("Rock", "락");
        entityManager.persistAndFlush(rockGenre);

        Instant releaseDate = Instant.now();

        Track rockTrack1 = Track.create("rock-1", "Rock Artist 1", "Rock Album 1", "Rock Track 1",
                "https://example.com/preview/rock1.mp3", "https://example.com/track/rock1", "https://example.com/art/rock1.jpg",
                releaseDate, rockGenre, "US", "ITUNES");
        Track inactiveTrack = Track.create("rock-2", "Rock Artist 2", "Rock Album 2", "Rock Track 2",
                "https://example.com/preview/rock2.mp3", "https://example.com/track/rock2", "https://example.com/art/rock2.jpg",
                releaseDate, rockGenre, "US", "ITUNES");
        Track rockTrack3 = Track.create("rock-3", "Rock Artist 3", "Rock Album 3", "Rock Track 3",
                "https://example.com/preview/rock3.mp3", "https://example.com/track/rock3", "https://example.com/art/rock3.jpg",
                releaseDate, rockGenre, "US", "ITUNES");

        ReflectionTestUtils.setField(inactiveTrack, "isActive", false);
        entityManager.persistAndFlush(rockTrack1);
        entityManager.persistAndFlush(inactiveTrack);
        entityManager.persistAndFlush(rockTrack3);

        User user = User.create("test@gmail.com", "nickname");
        entityManager.persistAndFlush(user);

        UserGenre userWithRockGenre = UserGenre.create(user, rockGenre);
        entityManager.persistAndFlush(userWithRockGenre);

        List<Track> result = trackRepository.findRandomTracksExceptHyped(user.getId(), 3, 0, 0);
        assertThat(result).extracting(Track::getId).containsExactlyInAnyOrder(rockTrack1.getId(), rockTrack3.getId());
    }

    /// 예전엔 선호 장르 안의 곡만 나오는지 보던 테스트다. 장르 선택 화면을 걷어낸 뒤로
    /// user_genres는 기존 유저만 값을 갖고 고칠 수도 없는 죽은 설정이 돼서, 읽으면 그 유저들만
    /// 좁은 풀에 갇힌다. **이제 뜻이 뒤집혀 "장르 행이 있어도 안 본다"가 지켜야 할 성질이다.**
    @Test
    @DisplayName("user_genres 행이 있어도 후보를 좁히지 않는다")
    void preferGenreTrackTest() {
        Genre rockGenre = Genre.create("Rock", "락");
        entityManager.persistAndFlush(rockGenre);

        Genre balladGenre = Genre.create("Ballad", "발라드");
        entityManager.persistAndFlush(balladGenre);

        Instant releaseDate = Instant.now();

        for (int i = 1; i <= 10; i++) {
            Track rockTrack = Track.create("rock-" + i, "Rock Artist " + i, "Rock Album " + i, "Rock Track " + i,
                    "https://example.com/preview/rock" + i + ".mp3", "https://example.com/track/rock" + i,
                    "https://example.com/art/rock" + i + ".jpg", releaseDate, rockGenre, "US", "ITUNES");
            entityManager.persistAndFlush(rockTrack);
        }

        for (int i = 1; i <= 10; i++) {
            Track balladTrack = Track.create("ballad-" + i, "ballad Artist " + i, "ballad Album " + i, "ballad Track " + i,
                    "https://example.com/preview/ballad" + i + ".mp3", "https://example.com/track/ballad" + i,
                    "https://example.com/art/ballad" + i + ".jpg", releaseDate, balladGenre, "US", "ITUNES");
            entityManager.persistAndFlush(balladTrack);
        }

        User user = User.create("test@gmail.com", "nickname");
        entityManager.persistAndFlush(user);

        UserGenre userWithRockGenre = UserGenre.create(user, rockGenre);
        entityManager.persistAndFlush(userWithRockGenre);

        // 유저는 Rock만 골라 뒀는데도 발라드까지 20곡 전부 나와야 한다.
        assertThat(trackRepository.findRandomTracksExceptHyped(user.getId(), 20, 0, 0)).hasSize(20)
                .extracting(Track::getGenre).extracting(Genre::getGenreNameKo).contains("발라드");
    }

    @Test
    @DisplayName("트랙 검색기능 테스트")
    void searchTrackTest() {
        Genre rockGenre = Genre.create("Rock", "락");
        entityManager.persistAndFlush(rockGenre);

        Instant releaseDate = Instant.now();

        List<Track> rockTracks = new ArrayList<>();
        for (int i = 1; i <= 10; i ++) {
            Track rockTrack = Track.create("rock-" + i, "Rock Artist " + i, "Rock Album " + i, "Rock Track " + i,
                    "https://example.com/preview/rock" + i + ".mp3", "https://example.com/track/rock" + i,
                    "https://example.com/art/rock" + i + ".jpg", releaseDate, rockGenre, "US", "ITUNES");
            entityManager.persistAndFlush(rockTrack);
            rockTracks.add(rockTrack);
        }

        for (int i = 11; i <= 20; i ++) {
            Track rockTrack = Track.create("rock-" + i, "search Rock Artist " + i, "Rock Album " + i, "search Rock Track " + i,
                    "https://example.com/preview/rock" + i + ".mp3", "https://example.com/track/rock" + i,
                    "https://example.com/art/rock" + i + ".jpg", releaseDate, rockGenre, "US", "ITUNES");
            entityManager.persistAndFlush(rockTrack);
            rockTracks.add(rockTrack);
        }

        List<Track> searchTracks1 = trackRepository.findTracksWithSearchKeyword("search", 10, 0);
        assertThat(searchTracks1).extracting(Track::getId).containsExactlyElementsOf(rockTracks.subList(10, 20).stream().map(Track::getId).toList());

        List<Track> searchTracks2 = trackRepository.findTracksWithSearchKeyword("search", 10, 10);
        assertThat(searchTracks2).isEmpty();

        List<Track> searchTracksUpper = trackRepository.findTracksWithSearchKeyword("SEARCH", 10, 0);
        assertThat(searchTracksUpper).extracting(Track::getId).containsExactlyElementsOf(rockTracks.subList(10, 20).stream().map(Track::getId).toList());

        // ko 컬럼도 검색 대상: 기본값은 로마자여도 한글 검색어로 매칭돼야 함
        Track koTrack = Track.create("ko-search", "IU", "Album", "Love wins all",
                "https://ex/p.mp3", "https://ex/v", "https://ex/a.jpg", releaseDate, rockGenre, "USA", "ITUNES");
        koTrack.applyKoLocalization("아이유", "러브 윈즈 올", "앨범", "https://music.apple.com/kr/album/1");
        entityManager.persistAndFlush(koTrack);

        assertThat(trackRepository.findTracksWithSearchKeyword("아이유", 10, 0)).extracting(Track::getId).containsExactly(koTrack.getId());
        assertThat(trackRepository.findTracksWithSearchKeyword("러브 윈즈", 10, 0)).extracting(Track::getId).containsExactly(koTrack.getId());
    }

    @Test
    @DisplayName("ko enrichment: 미체크 조회 → 매칭 apply / 미매칭 mark, 표시 폴백")
    void koEnrichmentTest() {
        Genre genre = Genre.create("Pop", "팝");
        entityManager.persistAndFlush(genre);

        Instant releaseDate = Instant.now();
        Track matched = Track.create("ext-1", "IU", "Album", "Love wins all",
                "https://ex/p1.mp3", "https://music.apple.com/us/album/1", "https://ex/a1.jpg", releaseDate, genre, "USA", "ITUNES");
        Track unmatched = Track.create("ext-2", "SomeUsArtist", "Album2", "Track2",
                "https://ex/p2.mp3", "https://music.apple.com/us/album/2", "https://ex/a2.jpg", releaseDate, genre, "USA", "ITUNES");
        entityManager.persistAndFlush(matched);
        entityManager.persistAndFlush(unmatched);

        // ko_checked 기본 false → 둘 다 미체크 큐에 잡힘
        assertThat(trackRepository.findUncheckedExternalIds(190)).containsExactlyInAnyOrder("ext-1", "ext-2");

        matched.applyKoLocalization("아이유", "Love wins all", "앨범", "https://music.apple.com/kr/album/1");
        unmatched.markKoChecked();
        entityManager.flush();
        entityManager.clear();

        // 큐 소진
        assertThat(trackRepository.findUncheckedExternalIds(190)).isEmpty();

        // 표시 폴백: ko 로케일이면 ko값, ko값 없으면 기존값
        Track reloadedMatched = trackRepository.findByExternalIdIn(List.of("ext-1")).get(0);
        assertThat(reloadedMatched.displayArtistName(Locale.KOREAN)).isEqualTo("아이유");
        assertThat(reloadedMatched.displayTrackViewUrl(Locale.KOREAN)).isEqualTo("https://music.apple.com/kr/album/1");
        assertThat(reloadedMatched.displayArtistName(Locale.ENGLISH)).isEqualTo("IU");
        // trackName은 KR값이 기존과 동일 → null 유지, 표시는 폴백
        assertThat(reloadedMatched.getTrackNameKo()).isNull();
        assertThat(reloadedMatched.displayTrackName(Locale.KOREAN)).isEqualTo("Love wins all");

        Track reloadedUnmatched = trackRepository.findByExternalIdIn(List.of("ext-2")).get(0);
        assertThat(reloadedUnmatched.displayArtistName(Locale.KOREAN)).isEqualTo("SomeUsArtist");
        assertThat(reloadedUnmatched.displayTrackViewUrl(Locale.KOREAN)).isEqualTo("https://music.apple.com/us/album/2");
    }

    @Autowired
    GenreRepository genreRepository;
    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    private static Track track(String externalId, Genre genre) {
        return Track.create(externalId, "A", "Album", "Song", "preview", "view", "art", Instant.now(), genre, "US", "ITUNES");
    }

    @Test
    @DisplayName("접힌 장르를 iTunes 이름으로 되돌린다 — 처음 보는 장르는 만들고, 조회 안 된 곡은 그대로, 벡터 사본도 맞춘다")
    void unfoldGenres() {
        Genre alternative = entityManager.persistAndFlush(Genre.create("Alternative", "얼터너티브"));
        Track folded = entityManager.persistAndFlush(track("101", alternative));
        Track gone = entityManager.persistAndFlush(track("102", alternative));
        String cols = java.util.stream.IntStream.range(0, 32).mapToObj(i -> "v" + i).collect(java.util.stream.Collectors.joining(","));
        jdbc.update("INSERT INTO track_vectors (track_id, genre_id," + cols + ") VALUES (?, ?" + ",0".repeat(32) + ")",
                folded.getId(), alternative.getId());

        entityManager.clear();

        int changed = new GenreService(genreRepository, trackRepository).applyItunesGenres(List.of("101", "102"),
                List.of(new ItunesItem("track", 101L, 1L, "a", "b", "c", "art", "p", "v", null, "Singer/Songwriter", null, "US")));
        entityManager.flush();
        entityManager.clear();

        assertThat(changed).isEqualTo(1);
        Genre unfolded = genreRepository.findByGenreNameEn("Singer/Songwriter").orElseThrow();
        assertThat(trackRepository.findById(folded.getId()).orElseThrow().getGenre().getId()).isEqualTo(unfolded.getId());
        assertThat(trackRepository.findById(gone.getId()).orElseThrow().getGenre().getId()).isEqualTo(alternative.getId());
        assertThat(jdbc.queryForObject("SELECT genre_id FROM track_vectors WHERE track_id = ?", Long.class, folded.getId()))
                .isEqualTo(unfolded.getId());
    }
}
