package com.rta.dignify.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

/// 에디터 픽 = 어드민이 [적용]한 큐레이션 세트 한 벌(`TODO.md` P1-d 4).
///
/// `curation_tracks`는 "지금 걸린 세트"만 들고 있어(빠진 곡은 꺼질 뿐) 지난 세트를 묶어 볼 수 없다.
/// 적용할 때마다 한 행을 남겨 Picks 화면의 에디터 픽으로 쓴다. 곡은 `weekly_picks`처럼 순서대로 jsonb에 고정한다.
@Table(name = "curation_sets")
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CurationSet extends BaseTimeEntity {

    @Id
    @Column(name = "curation_set_id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "title", length = 120, nullable = false)
    private String title;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "track_ids", nullable = false)
    private List<Long> trackIds;

    /// 과거 세트를 복원해 넣을 때 created_at과 달라진다 — 정렬은 이 값으로 한다.
    @Column(name = "published_at", nullable = false)
    private Instant publishedAt;

    private CurationSet(String title, List<Long> trackIds, Instant publishedAt) {
        this.title = title;
        this.trackIds = trackIds;
        this.publishedAt = publishedAt;
    }

    public static CurationSet create(String title, List<Long> trackIds, Instant publishedAt) {
        return new CurationSet(title, trackIds, publishedAt);
    }

    public void reviseTracks(List<Long> trackIds) {
        this.trackIds = trackIds;
    }
}
