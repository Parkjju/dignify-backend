package com.rta.dignify.service;

import com.rta.dignify.client.discord.DiscordNotifier;
import com.rta.dignify.domain.ScheduledPush;
import com.rta.dignify.domain.ScheduledPush.Status;
import com.rta.dignify.dto.PushBroadcast;
import com.rta.dignify.global.exception.BusinessException;
import com.rta.dignify.global.exception.ErrorCode;
import com.rta.dignify.repository.ScheduledPushRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/// 예약 공지 푸시. 발송은 `PushService.broadcast` 그대로라 동의·빌드·야간 규칙도 보내는 그 순간 기준으로 걸린다.
/// 앱 안 타이머(@Scheduled)를 안 쓰는 이유: Cloud Run은 요청 밖에서 CPU를 거둬 제때 안 돈다.
@ConditionalOnProperty(name = "apns.enabled", havingValue = "true")
@Slf4j
@RequiredArgsConstructor
@Service
public class ScheduledPushService {
    private final ScheduledPushRepository repository;
    private final PushService pushService;
    private final DiscordNotifier discordNotifier;
    private final AdminService adminService;

    public ScheduledPush create(PushBroadcast b, Instant sendAt) {
        if (sendAt == null || !sendAt.isAfter(Instant.now()))
            throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID, "예약 시각은 지금 이후여야 한다");
        return repository.save(ScheduledPush.of(b.title(), b.body(), b.type(), b.force(), b.userId(), b.minBuild(), sendAt));
    }

    public List<ScheduledPush> list() {
        return repository.findTop50ByOrderBySendAtDesc();
    }

    /// 문구만 고친다. 시각·대상·곡은 그대로.
    public void reviseText(Long id, String title, String body) {
        if (title == null || title.isBlank() || body == null || body.isBlank())
            throw new BusinessException(ErrorCode.METHOD_ARGUMENT_NOT_VALID, "제목과 본문은 비울 수 없다");
        if (repository.reviseText(id, title.strip(), body.strip(), Instant.now()) == 0)
            throw new BusinessException(ErrorCode.DATA_INTEGRITY_VIOLATION, "고칠 수 없는 예약이다(발송 시각이 지났거나 취소됨)");
    }

    public void cancel(Long id) {
        if (repository.transition(id, Status.PENDING, Status.CANCELED) == 0)
            throw new BusinessException(ErrorCode.DATA_INTEGRITY_VIOLATION, "대기 중인 예약이 아니다(이미 발송됐거나 취소됨)");
    }

    /// 시각이 지난 대기 건을 보낸다. 한 건이 실패해도 나머지는 보낸다. 보낸 건수를 돌려준다.
    // ponytail: 요청 하나에서 순서대로 보낸다. 한 번에 몇 건씩 몰려 300s 기한에 걸리면 그때 나눈다.
    public int runDue() {
        int done = 0;
        for (ScheduledPush p : repository.findByStatusAndSendAtLessThanEqualOrderBySendAt(Status.PENDING, Instant.now())) {
            if (repository.transition(p.getId(), Status.PENDING, Status.SENDING) == 0) continue; // 취소됐거나 다른 요청이 잡았다
            try {
                // 자동 큐레이션: 세트를 먼저 바꾼다. 곡이 내려가 실패하면 푸시도 안 나간다(빈 세트로 보내지 않게).
                if (p.getTrackIds() != null) adminService.replaceCurationSet(p.getSetTitle(), p.getTrackIds());
                int sent = pushService.broadcast(p.getTitle(), p.getBody(), p.getType(), p.isForce(), p.getUserId(), p.getMinBuild());
                p.sent(sent);
                discordNotifier.notify("⏰ 예약 푸시 발송: " + p.getTitle() + " — " + sent + "대");
            } catch (RuntimeException e) {
                log.error("[scheduled-push] {} 발송 실패", p.getId(), e);
                p.failed(e.getMessage());
                discordNotifier.notify("❌ 예약 푸시 실패: " + p.getTitle() + " — " + e.getMessage());
            }
            repository.save(p);
            done++;
        }
        return done;
    }
}
