package com.rta.dignify.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/// 유저가 픽 커버로 올린 사진 한 장(「내 사진」, `TODO.md` P1-d 5).
///
/// 올릴 때는 검수하지 않고 **픽을 올릴 때** Cloud Vision SafeSearch로 본다(기획). 결과는 여기 남겨 같은 사진을
/// 다시 고를 때 또 부르지 않는다. 차단되면 GCS 객체를 지우고 「내 사진」에서도 뺀다 — 행은 남겨 몇 번 막혔는지 셀 수 있게.
@Table(name = "pick_cover_photos", indexes = @Index(name = "idx_pick_cover_photos_user", columnList = "user_id, pick_cover_photo_id"))
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PickCoverPhoto extends BaseTimeEntity {

    public enum Status { PENDING, PASSED, BLOCKED }

    @Id
    @Column(name = "pick_cover_photo_id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false, updatable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User user;

    @Column(name = "object_name", nullable = false, length = 200)
    private String objectName;

    @Column(name = "url", nullable = false, length = 300)
    private String url;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 10)
    private Status status = Status.PENDING;

    private PickCoverPhoto(User user, String objectName, String url) {
        this.user = user;
        this.objectName = objectName;
        this.url = url;
    }

    public static PickCoverPhoto create(User user, String objectName, String url) {
        return new PickCoverPhoto(user, objectName, url);
    }

    public void judge(boolean safe) {
        this.status = safe ? Status.PASSED : Status.BLOCKED;
    }
}
