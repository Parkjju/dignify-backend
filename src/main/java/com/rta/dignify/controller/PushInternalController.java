package com.rta.dignify.controller;

import com.rta.dignify.domain.ScheduledPush;
import com.rta.dignify.dto.PushBroadcast;
import com.rta.dignify.global.security.InternalSecrets;
import com.rta.dignify.service.PushService;
import com.rta.dignify.service.ScheduledPushService;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

// PushService와 같은 조건. 키가 없는 로컬 bootRun에선 이 엔드포인트 자체가 없다.
@ConditionalOnProperty(name = "apns.enabled", havingValue = "true")
@RequiredArgsConstructor
@RestController
public class PushInternalController {
    private final PushService pushService;
    private final ScheduledPushService scheduledPushService;
    private final InternalSecrets internalSecrets;

    /// 공지 발송. userId가 없으면 전체, 있으면 그 유저에게만. 발송 대수를 돌려준다.
    @PostMapping("/internal/push/broadcast")
    public ResponseEntity<Integer> broadcast(@RequestHeader("X-Cron-Secret") String secret, @Valid @RequestBody PushBroadcast body) {
        internalSecrets.verifyAdmin(secret);
        return ResponseEntity.ok(pushService.broadcast(body.title(), body.body(), body.type(), body.force(), body.userId(), body.minBuild()));
    }

    public record ScheduleRequest(@Valid @NotNull PushBroadcast push, @NotNull Instant sendAt) {}

    /// 예약 발송 등록(어드민 화면). sendAt은 ISO-8601(화면이 KST 입력을 바꿔 보낸다).
    @PostMapping("/internal/push/scheduled")
    public ScheduledPush schedule(@RequestHeader("X-Cron-Secret") String secret, @Valid @RequestBody ScheduleRequest body) {
        internalSecrets.verifyAdmin(secret);
        return scheduledPushService.create(body.push(), body.sendAt());
    }

    @GetMapping("/internal/push/scheduled")
    public List<ScheduledPush> scheduled(@RequestHeader("X-Cron-Secret") String secret) {
        internalSecrets.verifyAdmin(secret);
        return scheduledPushService.list();
    }

    public record ScheduledTextUpdate(String title, String body) {}

    @PutMapping("/internal/push/scheduled/{id}")
    public ResponseEntity<Void> reviseText(@RequestHeader("X-Cron-Secret") String secret, @PathVariable Long id,
                                           @RequestBody ScheduledTextUpdate body) {
        internalSecrets.verifyAdmin(secret);
        scheduledPushService.reviseText(id, body.title(), body.body());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/internal/push/scheduled/{id}/cancel")
    public ResponseEntity<Void> cancel(@RequestHeader("X-Cron-Secret") String secret, @PathVariable Long id) {
        internalSecrets.verifyAdmin(secret);
        scheduledPushService.cancel(id);
        return ResponseEntity.noContent().build();
    }

    /// Cloud Scheduler `dignify-scheduled-push`가 5분마다 부른다(크론 시크릿). 발송까지 요청 안에서 끝낸다.
    @PostMapping("/internal/cron/scheduled-pushes")
    public Map<String, Integer> runDue(@RequestHeader("X-Cron-Secret") String secret) {
        internalSecrets.verifyCron(secret);
        return Map.of("processed", scheduledPushService.runDue());
    }
}
