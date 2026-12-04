package com.rta.dignify.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/// 어드민이 예약한 공지 푸시. 값은 `/internal/push/broadcast` 본문 그대로에 발송 시각만 더했다.
/// Cloud Scheduler가 5분마다 `/internal/cron/scheduled-pushes`를 불러 시각이 지난 PENDING을 보낸다.
/// 행은 어드민이 손으로 만든 만큼만 생긴다(유저 수와 무관).
@Table(name = "scheduled_pushes", indexes = @Index(name = "idx_scheduled_pushes_status_send_at", columnList = "status, send_at"))
@Entity @Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ScheduledPush {
    public enum Status { PENDING, SENDING, SENT, FAILED, CANCELED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "scheduled_push_id")
    private Long id;

    @Column(nullable = false, length = 500)
    private String title;

    @Column(nullable = false, length = 1000)
    private String body;

    @Column(length = 30)
    private String type;

    @Column(nullable = false)
    private boolean force;

    @Column(name = "target_user_id")
    private Long userId;

    @Column(name = "min_build")
    private Integer minBuild;

    @Column(name = "send_at", nullable = false)
    private Instant sendAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Status status;

    /// SENT면 발송 대수, FAILED면 null.
    private Integer sent;

    @Column(length = 500)
    private String error;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "done_at")
    private Instant doneAt;

    public static ScheduledPush of(String title, String body, String type, boolean force, Long userId, Integer minBuild, Instant sendAt) {
        ScheduledPush p = new ScheduledPush();
        p.title = title;
        p.body = body;
        p.type = type;
        p.force = force;
        p.userId = userId;
        p.minBuild = minBuild;
        p.sendAt = sendAt;
        p.status = Status.PENDING;
        p.createdAt = Instant.now();
        return p;
    }

    public void sent(int devices) {
        status = Status.SENT;
        sent = devices;
        doneAt = Instant.now();
    }

    public void failed(String message) {
        status = Status.FAILED;
        error = message == null ? null : message.substring(0, Math.min(500, message.length()));
        doneAt = Instant.now();
    }
}
