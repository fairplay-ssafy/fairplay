package com.fairplay.global.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.history.domain.HistoryTargetType;
import com.fairplay.global.history.domain.StatusHistory;
import com.fairplay.global.history.domain.StatusHistoryStatus;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** 트랜잭션 경계(커밋·롤백·MANDATORY)를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class StatusHistoryRecorderIntegrationTest {

  /** 실제 도메인 enum이 아직 없어서 쓰는 테스트용 상태. */
  enum TestStatus {
    HELD,
    CONFIRMED,
    EXPIRED
  }

  @Autowired StatusHistoryRecorder recorder;
  @Autowired StatusHistoryRepository statusHistoryRepository;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;

  @BeforeEach
  void cleanUp() {
    jdbcTemplate.update("DELETE FROM status_history");
  }

  @Test
  @DisplayName("트랜잭션이 커밋되면 status_history에 모든 컬럼이 채워진 1행이 남는다")
  void recordsOneRowOnCommit() {
    LocalDateTime dbNowBefore = jdbcTemplate.queryForObject("SELECT NOW(6)", LocalDateTime.class);

    transactionTemplate.executeWithoutResult(
        status ->
            recorder.record(
                HistoryTargetType.RESERVATION,
                10L,
                TestStatus.HELD,
                TestStatus.EXPIRED,
                "TIMEOUT"));

    List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM status_history");
    assertThat(rows).hasSize(1);
    Map<String, Object> row = rows.get(0);
    assertThat(row.get("target_type")).isEqualTo("RESERVATION");
    assertThat(((Number) row.get("target_id")).longValue()).isEqualTo(10L);
    assertThat(row.get("from_status")).isEqualTo("HELD");
    assertThat(row.get("to_status")).isEqualTo("EXPIRED");
    assertThat(row.get("reason")).isEqualTo("TIMEOUT");
    assertThat(row.get("event_id")).isNull();
    assertThat(row.get("status")).isEqualTo("RECORDED");
    assertThat(row.get("created_at")).isNotNull();
    assertThat(row.get("updated_at")).isNotNull();

    // created_at은 DB 기본값이 채운다. NOW(6)과 같은 JDBC 경로로 읽어 비교한다
    // (Hibernate는 jdbc.time_zone 설정으로 변환해 읽으므로 JVM 시간대에 따라 값이 달라질 수 있다)
    LocalDateTime createdAt =
        jdbcTemplate.queryForObject(
            "SELECT created_at FROM status_history WHERE target_id = 10", LocalDateTime.class);
    assertThat(createdAt).isAfterOrEqualTo(dbNowBefore);

    // JPA 엔티티에도 읽혀 온다
    List<StatusHistory> histories =
        statusHistoryRepository.findByTargetTypeAndTargetIdOrderByIdAsc(
            HistoryTargetType.RESERVATION, 10L);
    assertThat(histories).hasSize(1);
    StatusHistory history = histories.get(0);
    assertThat(history.getStatus()).isEqualTo(StatusHistoryStatus.RECORDED);
    assertThat(history.getCreatedAt()).isNotNull();
  }

  @Test
  @DisplayName("같은 트랜잭션이 예외로 롤백되면 이력도 남지 않는다")
  void rollsBackWithCallerTransaction() {
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> {
                      recorder.record(
                          HistoryTargetType.RESERVATION,
                          11L,
                          TestStatus.HELD,
                          TestStatus.CONFIRMED,
                          null);
                      // INSERT가 DB로 나갔는지 확인한다. JdbcTemplate은 JPA 1차 캐시를 거치지 않고,
                      // JpaTransactionManager가 묶어 둔 같은 커넥션으로 커밋 전 행을 읽는다.
                      statusHistoryRepository.flush();
                      assertThat(
                              jdbcTemplate.queryForObject(
                                  "SELECT COUNT(*) FROM status_history WHERE target_id = 11",
                                  Integer.class))
                          .isEqualTo(1);
                      throw new IllegalStateException("상태 변경 실패");
                    }))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("상태 변경 실패");

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("from이 null이면 생성 전이로 from_status가 NULL이다")
  void nullFromMeansCreation() {
    transactionTemplate.executeWithoutResult(
        status -> recorder.record(HistoryTargetType.WAITLIST, 12L, null, TestStatus.HELD, null));

    Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM status_history");
    assertThat(row.get("from_status")).isNull();
    assertThat(row.get("to_status")).isEqualTo("HELD");
    assertThat(row.get("reason")).isNull();
  }

  @Test
  @DisplayName("eventId를 주지 않으면 event_id가 NULL이고, 주면 그 값이 저장된다")
  void storesEventIdOnlyWhenGiven() {
    String eventId = UUID.randomUUID().toString();

    transactionTemplate.executeWithoutResult(
        status -> {
          recorder.record(
              HistoryTargetType.PAYMENT, 13L, TestStatus.HELD, TestStatus.CONFIRMED, null);
          recorder.record(
              HistoryTargetType.PAYMENT,
              14L,
              TestStatus.HELD,
              TestStatus.CONFIRMED,
              "LATE_APPROVAL",
              eventId);
        });

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT event_id FROM status_history WHERE target_id = 13", String.class))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT event_id FROM status_history WHERE target_id = 14", String.class))
        .isEqualTo(eventId);
  }

  @Test
  @DisplayName("트랜잭션 없이 호출하면 IllegalTransactionStateException이 나고 이력이 남지 않는다")
  void failsWithoutTransaction() {
    assertThatThrownBy(
            () ->
                recorder.record(
                    HistoryTargetType.RESERVATION,
                    15L,
                    TestStatus.HELD,
                    TestStatus.CONFIRMED,
                    null))
        .isInstanceOf(IllegalTransactionStateException.class);

    assertThat(countRows()).isZero();
  }

  @Test
  @DisplayName("SLOT 타입이면 ck_history_target CHECK를 통과해 저장된다")
  void slotTargetPassesCheckConstraint() {
    transactionTemplate.executeWithoutResult(
        status ->
            recorder.record(
                HistoryTargetType.SLOT,
                16L,
                TestStatus.HELD,
                TestStatus.CONFIRMED,
                "WAITLIST_EXHAUSTED"));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT target_type FROM status_history WHERE target_id = 16", String.class))
        .isEqualTo("SLOT");
  }

  @Test
  @DisplayName("필수 인자가 없거나 길이를 넘으면 표준 예외가 나고 이력이 남지 않는다")
  void rejectsInvalidArguments() {
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status ->
                        recorder.record(HistoryTargetType.RESERVATION, 17L, null, null, null)))
        .isInstanceOf(NullPointerException.class);
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status ->
                        recorder.record(
                            HistoryTargetType.RESERVATION,
                            17L,
                            null,
                            TestStatus.HELD,
                            "R".repeat(31))))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status ->
                        recorder.record(
                            HistoryTargetType.RESERVATION,
                            17L,
                            null,
                            TestStatus.HELD,
                            null,
                            "E".repeat(37))))
        .isInstanceOf(IllegalArgumentException.class);

    assertThat(countRows()).isZero();
  }

  private int countRows() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM status_history", Integer.class);
  }
}
