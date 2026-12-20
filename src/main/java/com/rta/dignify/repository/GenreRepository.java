package com.rta.dignify.repository;

import com.rta.dignify.domain.Genre;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface GenreRepository extends JpaRepository<Genre, Long> {
    Optional<Genre> findByGenreNameEn(String genreNameEn);

    Optional<Genre> findByGenreNameKo(String genreNameKo);

    /// `GET /genres`. 장르 선택 화면이 있던 구버전 앱(iOS 1.1.0 이전)만 부른다. 수집 장르를 펼친 뒤에도
    /// 그 화면이 수십 개로 길어지지 않게 예전 13개로 묶어 둔다. 구버전이 사라지면 API째 지울 것.
    @Query(value = "SELECT DISTINCT g.* FROM genres g " +
            "JOIN tracks t ON t.genre_id = g.genre_id AND t.is_active IS TRUE " +
            "WHERE g.genre_name_en IN ('Rock', 'Hip-Hop/Rap', 'Pop', 'Jazz', 'Dance', 'Country', 'R&B/Soul', " +
            "'K-Pop', 'Electronic', 'CCM', 'Latin', 'Alternative', 'Soundtrack')",
            nativeQuery = true)
    List<Genre> findGenresWithActiveTracks();

    /// 한글 이름은 모르니 영어 이름을 그대로 넣는다(시드된 장르도 대부분 그렇다).
    @Modifying
    @Query(value = "INSERT INTO genres (genre_name_en, genre_name_ko, created_at, updated_at) " +
            "VALUES (:name, :name, NOW(), NOW()) ON CONFLICT DO NOTHING", nativeQuery = true)
    void insertIfAbsent(String name);
}
