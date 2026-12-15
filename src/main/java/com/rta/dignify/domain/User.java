package com.rta.dignify.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

@Table(name = "users")
@Entity
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseTimeEntity {

    @Id
    @Column(name = "user_id")
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(unique = true, nullable = false)
    private String email;

    @Column(unique = true, nullable = false, length = 20)
    private String nickname;

    @Column(name = "is_onboarding_complete", nullable = false)
    private Boolean isOnboardingComplete = false;

    /// 디깅 성향. 켜져 있으면 피드가 하입한 곡과 무드가 가까운 순으로 오고, 꺼져 있으면
    /// 제약 없는 무작위로 온다. **기본값은 켜짐이라 지금 동작이 그대로 유지된다.**
    ///
    /// `@ColumnDefault`가 필요한 이유는 이미 행이 있는 테이블에 NOT NULL 컬럼을 붙이기
    /// 때문이다. DEFAULT 없이는 ddl-auto=update의 ALTER TABLE이 실패해 앱이 안 뜬다.
    @ColumnDefault("true")
    @Column(name = "digging_mode", nullable = false)
    private Boolean diggingMode = true;

    @Column(name = "deleted_at")
    private Instant deletedAt;

    /// 광고성 알림(큐레이션·신곡·주간 추천) 수신 동의. **OS 알림 권한과 별개다** — 권한은 광고 수신
    /// 동의가 아니다(정보통신망법 제50조, KISA 안내서 Q&A 02-03). 기본 false라 동의 팝업을 거친 유저만 true다.
    @ColumnDefault("false")
    @Column(name = "ad_push_consent", nullable = false)
    private Boolean adPushConsent = false;

    /// 마지막 동의·거부 처리 시각. 앱의 결과 통지(제50조 7항)와 2년 재확인(8항)의 기준이다.
    @Column(name = "ad_push_consent_at")
    private Instant adPushConsentAt;

    /// 야간(21~08시) 광고성 알림 수신 동의(제50조 3항). null = 미응답 — 앱의 야간 동의 팝업 조건이다.
    @Column(name = "ad_push_night_consent")
    private Boolean adPushNightConsent;

    @Column(name = "ad_push_night_consent_at")
    private Instant adPushNightConsentAt;

    /// 무드 피드 진행 위치. null이면 처음부터다(게스트·시드 없는 유저는 안 쓴다).
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "feed_state")
    private FeedState feedState;

    /// 테스트 계정 표시. 어드민 「테스트 계정」 탭의 데이터 끄기·켜기는 이 표시가 켜진 계정에만 된다(TestAccountService).
    @ColumnDefault("false")
    @Column(name = "is_test_account", nullable = false)
    private Boolean isTestAccount = false;

    private User(String email, String nickname) {
        this.email = email;
        this.nickname = nickname;
    }

    public static User create(String email, String nickname) {
        return new User(email, nickname);
    }

    public void deleteUser() {
        this.deletedAt = Instant.now();
    }

    public void changeNickname(String nickname) {
        this.nickname = nickname;
    }

    public void completeOnboarding() {
        this.isOnboardingComplete = true;
    }

    public void changeDiggingMode(boolean enabled) {
        this.diggingMode = enabled;
    }

    public void changeAdPushConsent(boolean consent, Instant now) {
        this.adPushConsent = consent;
        this.adPushConsentAt = now;
        // 광고성을 끄면 야간도 꺼진다. 미응답(null)은 그대로 둬야 다시 동의했을 때 야간 팝업이 뜬다.
        if (!consent && Boolean.TRUE.equals(adPushNightConsent)) changeAdPushNightConsent(false, now);
    }

    /// 미응답으로 되돌린다 — TestFlight 테스터 전용(어드민). 동의 이력을 지우는 동작이라 일반 유저엔 금지.
    /// `changeAdPushConsent`를 쓰면 `_at`이 찍혀 「응답함」이 된다.
    public void resetAdPushConsent() {
        this.adPushConsent = false;
        this.adPushConsentAt = null;
        this.adPushNightConsent = null;
        this.adPushNightConsentAt = null;
    }

    public void changeAdPushNightConsent(boolean consent, Instant now) {
        this.adPushNightConsent = consent;
        this.adPushNightConsentAt = now;
    }

    public void updateFeedState(FeedState feedState) {
        this.feedState = feedState;
    }
}
