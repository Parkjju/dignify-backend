package com.rta.dignify.repository;

import com.rta.dignify.domain.ScheduledPush;
import com.rta.dignify.domain.ScheduledPush.Status;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ScheduledPushRepositoryTest {

    @Autowired
    ScheduledPushRepository repository;

    @Test
    @DisplayName("시각이 지난 대기 건만 집히고, 대기→발송 중 전환은 한 번만 성공한다(취소된 건은 못 잡는다)")
    void dueAndClaimOnce() {
        Instant now = Instant.now();
        ScheduledPush due = repository.saveAndFlush(ScheduledPush.of("due", "b", null, false, null, null, now.minus(Duration.ofMinutes(1))));
        repository.saveAndFlush(ScheduledPush.of("later", "b", null, false, null, null, now.plus(Duration.ofHours(1))));
        ScheduledPush canceled = repository.saveAndFlush(ScheduledPush.of("canceled", "b", null, false, null, null, now.minus(Duration.ofMinutes(2))));
        assertThat(repository.transition(canceled.getId(), Status.PENDING, Status.CANCELED)).isEqualTo(1);

        assertThat(repository.findByStatusAndSendAtLessThanEqualOrderBySendAt(Status.PENDING, now))
                .extracting(ScheduledPush::getTitle).containsExactly("due");

        assertThat(repository.transition(due.getId(), Status.PENDING, Status.SENDING)).isEqualTo(1);
        assertThat(repository.transition(due.getId(), Status.PENDING, Status.SENDING)).isZero();
        assertThat(repository.transition(canceled.getId(), Status.PENDING, Status.SENDING)).isZero();
    }

    @Test
    @DisplayName("문구는 대기 중이고 시각이 안 지난 예약만 고쳐진다")
    void reviseText_onlyPendingFuture() {
        Instant now = Instant.now();
        ScheduledPush later = repository.saveAndFlush(ScheduledPush.of("old", "b", null, false, null, null, now.plus(Duration.ofHours(1))));
        ScheduledPush due = repository.saveAndFlush(ScheduledPush.of("due", "b", null, false, null, null, now.minus(Duration.ofMinutes(1))));

        assertThat(repository.reviseText(later.getId(), "new", "body", now)).isEqualTo(1);
        assertThat(repository.findById(later.getId()).orElseThrow().getTitle()).isEqualTo("new");
        assertThat(repository.reviseText(due.getId(), "new", "body", now)).isZero();

        repository.transition(later.getId(), Status.PENDING, Status.CANCELED);
        assertThat(repository.reviseText(later.getId(), "x", "y", now)).isZero();
    }
}
