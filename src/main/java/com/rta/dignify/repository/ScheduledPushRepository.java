package com.rta.dignify.repository;

import com.rta.dignify.domain.ScheduledPush;
import com.rta.dignify.domain.ScheduledPush.Status;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ScheduledPushRepository extends JpaRepository<ScheduledPush, Long> {
    /// 어드민 목록. 대기 중인 것 + 최근 처리분.
    List<ScheduledPush> findTop50ByOrderBySendAtDesc();

    List<ScheduledPush> findByStatusAndSendAtLessThanEqualOrderBySendAt(Status status, Instant now);

    /// 자동 큐레이션 초안이 이미 대기 중인지(크론 재실행 때 두 벌 안 만들게).
    boolean existsByStatusAndTrackIdsIsNotNull(Status status);

    Optional<ScheduledPush> findFirstByStatusAndTrackIdsIsNotNullOrderBySendAt(Status status);

    /// from 상태일 때만 to로 바꾼다. 1이면 이 요청이 잡은 것 — 겹친 요청이 같은 예약을 두 번 보내지 않게,
    /// 어드민 [취소]와 발송이 엇갈려도 한쪽만 이기게 한다.
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("UPDATE ScheduledPush p SET p.status = :to WHERE p.id = :id AND p.status = :from")
    int transition(Long id, Status from, Status to);
}
