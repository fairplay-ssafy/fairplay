package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.domain.EventType;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** 트랜잭션 경계(커밋·MANDATORY)를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class InboxRecorderIntegrationTest {

  private static final UUID EVENT_ID = UUID.randomUUID();

  @Autowired InboxRecorder inboxRecorder;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;

  @BeforeEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM inbox");
  }

  @Test
  @DisplayName("이미 기록한 이벤트면 false를 돌려주고 트랜잭션은 그대로 커밋된다")
  void returnsFalseOnDuplicateAndStillCommits() {
    assertThat(insert("succession")).isTrue();

    // 중복 뒤에 다른 그룹으로 남긴 행이 커밋되면 트랜잭션이 롤백 전용이 아니다
    transactionTemplate.executeWithoutResult(
        status -> {
          assertThat(insert("succession")).isFalse();
          assertThat(insert("other-group")).isTrue();
        });

    assertThat(countRows()).isEqualTo(2);
  }

  @Test
  @DisplayName("중복이 아닌 무결성 오류면 false로 바꾸지 않고 그대로 던진다")
  void throwsOtherIntegrityViolation() {
    assertThatThrownBy(() -> insert("g".repeat(51)))
        .isInstanceOf(DataIntegrityViolationException.class);

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("트랜잭션 없이 호출하면 IllegalTransactionStateException이 나고 기록이 남지 않는다")
  void failsWithoutTransaction() {
    assertThatThrownBy(
            () ->
                inboxRecorder.insertIfAbsent(
                    "succession", EVENT_ID, EventType.ReservationCancelled))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(countRows()).isZero();
  }

  private boolean insert(String consumerGroup) {
    return Boolean.TRUE.equals(
        transactionTemplate.execute(
            status ->
                inboxRecorder.insertIfAbsent(
                    consumerGroup, EVENT_ID, EventType.ReservationCancelled)));
  }

  private int countRows() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox", Integer.class);
  }
}
