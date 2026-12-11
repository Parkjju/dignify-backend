package com.rta.dignify.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

// 목록 인덱스는 부분 인덱스(WHERE is_deleted = FALSE)라 @Index로 표현이 안 된다 → DDL에서 직접 생성 (§10.1)
@Table(name = "picks")
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Pick extends BaseTimeEntity {

    @Id
    @Column(name = "pick_id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", updatable = false, nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User user;

    @Column(name = "title", length = 120)
    private String title;

    /// 한 줄 소개(선택). 100자·줄바꿈 3개는 `PickService.validatedDescription`이 막는다.
    @Column(name = "description", length = 100)
    private String description;

    /// 직접 올린 사진 커버(`pick_cover_photos.url`을 복사). null이면 앨범 커버다(`coverTrackId`).
    @Column(name = "cover_url", length = 300)
    private String coverUrl;

    /// 앨범을 커버로 고른 곡. null이면(구버전 앱 포함) 첫 곡을 따라간다.
    /// 앨범 주소를 `coverUrl`에 복사하지 않는 이유: 사진 커버와 구분이 안 되고, 앨범 이미지가 바뀌어도 옛 주소가 남는다.
    @Column(name = "cover_track_id")
    private Long coverTrackId;

    @Column(name = "is_official", nullable = false)
    private Boolean isOfficial = false;

    @Column(name = "is_deleted", nullable = false)
    private Boolean isDeleted = false;

    @Column(name = "max_notified_reactions", nullable = false)
    private Integer maxNotifiedReactions = 0;

    /// 픽 상세(= 재생 진입)가 몇 번 열렸나. 창작자에게 보이는 신호가 🔥뿐이라 실제 도달의
    /// 6.9%만 보이던 걸 메운다(`TODO.md` P1).
    ///
    /// `@ColumnDefault`가 없으면 **배포가 터진다** — `picks`에는 DEFAULT가 하나도 없어서
    /// `ddl-auto=update`가 내는 `add column … not null`이 기존 행에서 NOT NULL 위반이 된다.
    /// `User.diggingMode`와 같은 이유.
    @ColumnDefault("0")
    @Column(name = "play_count", nullable = false)
    private Integer playCount = 0;

    /// 어드민이 얹은 재생 수. 앱에는 playCount와 **합쳐서** 보내고(PickResponse), 판독은 playCount만 본다 —
    /// 한 칸에 섞으면 실제 재생과 구분이 안 된다(09-02 이전 추정 배분이 지금도 따로 빼고 보는 이유).
    /// `@ColumnDefault`는 playCount와 같은 이유로 필수다.
    @ColumnDefault("0")
    @Column(name = "seed_play_count", nullable = false)
    private Integer seedPlayCount = 0;

    private Pick(User user, String title, Boolean isOfficial) {
        this.user = user;
        this.title = title;
        this.isOfficial = isOfficial;
    }

    public static Pick create(User user, String title, Boolean isOfficial) {
        return new Pick(user, title, isOfficial);
    }

    public static Pick create(User user, String title, String description, String coverUrl, Long coverTrackId) {
        Pick pick = new Pick(user, title, false);
        pick.description = description;
        pick.changeCover(coverUrl, coverTrackId);
        return pick;
    }

    public void delete() {
        this.isDeleted = true;
    }

    /// 상세를 한 번 열었다. 목록 조회에서는 부르지 않는다 — 스크롤이 곧 재생이 돼버린다.
    ///
    /// ponytail: 읽고-더하고-쓰기라 같은 픽을 같은 순간에 연 두 요청이 겹치면 한 건을 잃는다.
    /// 하루 수십 건 규모에서 잃는 게 한 건이라 원자 UPDATE는 아직 안 산다. 규모가 오르면 그때 바꾼다.
    public void play() {
        this.playCount++;
    }

    public void changeTitle(String title) {
        this.title = title;
    }

    public void changeDescription(String description) {
        this.description = description;
    }

    public void changeCover(String coverUrl, Long coverTrackId) {
        this.coverUrl = coverUrl;
        this.coverTrackId = coverTrackId;
    }

    /// 반응 마일스톤 푸시를 보낸 지점을 기록한다(§10.5).
    /// 이 값이 없으면 누가 🔥를 눌렀다 껐다 다시 눌러 4→5→4→5가 될 때 같은 알림이 두 번 간다.
    public void markNotified(int reactionCount) {
        this.maxNotifiedReactions = reactionCount;
    }
}
