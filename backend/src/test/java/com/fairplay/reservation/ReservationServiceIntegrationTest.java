package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.HoldResult;
import com.fairplay.reservation.dto.ReservationResponse;
import com.fairplay.reservation.dto.SlotFullData;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

/** 커밋과 롤백 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. */
@SpringBootTest
@Import({
  TestcontainersConfiguration.class,
  ReservationServiceIntegrationTest.FixedClockConfig.class
})
class ReservationServiceIntegrationTest {

  private static final int PRICE = 6000;

  /**
   * 앱 시계를 DB 시각과 전혀 다른 날로 고정한다. 앱 시계로 기한을 계산하거나 비교하면 테스트가 실패한다. UTC로는 1월 1일, 서울로는 1월
   * 2일이라 예약 번호의 날짜가 서울 기준인지도 확인된다.
   */
  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClockConfig {

    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(Instant.parse("2020-01-01T15:30:00Z"), ClockConfig.SEOUL);
    }
  }

  @Autowired ReservationService reservationService;
  @Autowired HeldReservationInserter heldReservationInserter;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @MockitoSpyBean ReservationNoGenerator reservationNoGenerator;

  private Long userId;
  private Long otherUserId;
  private Long spaceId;

  @BeforeEach
  void setUp() {
    for (String table :
        List.of(
            "status_history", "reservation", "waitlist", "slot", "space", "facility", "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
    userId = insertUser("hold-1@example.com");
    otherUserId = insertUser("hold-2@example.com");
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('hold-test', '테스트 시설', '중구', 37.5, 127.0, 'PAID', '2026-12-01')");
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '테니스장1', 1, '테니스장', 'HOLD-TEST' FROM facility");
    spaceId = jdbcTemplate.queryForObject("SELECT id FROM space", Long.class);
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②는 항상 0행이어야 한다. */
  @AfterEach
  void consistencyQueriesReturnNoRows() {
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s
                LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED')
                GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)
                """))
        .as("① 슬롯 자리 수")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT r.user_id, s.slot_date FROM reservation r JOIN slot s ON s.id = r.slot_id
                WHERE r.status IN ('HELD','CONFIRMED') GROUP BY r.user_id, s.slot_date HAVING COUNT(*) > 1
                """))
        .as("② 1인 한도")
        .isEmpty();
  }

  @Test
  @DisplayName("자리가 있으면 1자리를 줄이고 HELD 예약과 이력 1행을 남긴다")
  void holdsSlot() {
    Long slotId = insertSlot(tomorrowAt(10), 2);

    HoldResult result = reservationService.hold(userId, slotId);

    assertThat(result.created()).isTrue();
    ReservationResponse reservation = result.reservation();
    assertThat(reservation.reservationNo()).matches("FP-0102-\\d{4}");
    assertThat(reservation.type()).isEqualTo(ReservationType.NORMAL);
    assertThat(reservation.status()).isEqualTo(ReservationStatus.HELD);
    assertThat(reservation.amount()).isEqualTo(PRICE);
    assertThat(remaining(slotId)).isEqualTo(1);

    Map<String, Object> row = jdbcTemplate.queryForMap("SELECT * FROM reservation");
    assertThat(((Number) row.get("id")).longValue()).isEqualTo(reservation.reservationId());
    assertThat(((Number) row.get("user_id")).longValue()).isEqualTo(userId);
    assertThat(((Number) row.get("slot_id")).longValue()).isEqualTo(slotId);
    assertThat(row.get("reservation_no")).isEqualTo(reservation.reservationNo());
    assertThat(row.get("status")).isEqualTo("HELD");

    Map<String, Object> history = jdbcTemplate.queryForMap("SELECT * FROM status_history");
    assertThat(history.get("target_type")).isEqualTo("RESERVATION");
    assertThat(((Number) history.get("target_id")).longValue())
        .isEqualTo(reservation.reservationId());
    assertThat(history.get("from_status")).isNull();
    assertThat(history.get("to_status")).isEqualTo("HELD");
  }

  @Test
  @DisplayName("결제 기한은 DB 시각에서 정확히 10분 뒤이고 응답도 같은 시각을 +09:00으로 준다")
  void calculatesExpiryFromDatabaseTime() {
    Long slotId = insertSlot(tomorrowAt(10), 1);
    LocalDateTime dbNowBefore = dbTime("SELECT NOW(6)");

    ReservationResponse reservation = reservationService.hold(userId, slotId).reservation();

    LocalDateTime dbNowAfter = dbTime("SELECT NOW(6)");
    LocalDateTime expiresAt = dbTime("SELECT expires_at FROM reservation");
    assertThat(expiresAt).isBetween(dbNowBefore.plusMinutes(10), dbNowAfter.plusMinutes(10));
    assertThat(reservation.expiresAt()).isEqualTo(expiresAt.atOffset(ZoneOffset.ofHours(9)));
    assertThat(reservation.expiresAt().getOffset()).isEqualTo(ZoneOffset.ofHours(9));
  }

  @Test
  @DisplayName("같은 슬롯을 다시 요청하면 기존 예약을 돌려주고 자리와 이력은 그대로다")
  void returnsExistingHold() {
    Long slotId = insertSlot(tomorrowAt(10), 2);
    HoldResult first = reservationService.hold(userId, slotId);

    HoldResult second = reservationService.hold(userId, slotId);

    assertThat(second.created()).isFalse();
    assertThat(second.reservation()).isEqualTo(first.reservation());
    assertThat(remaining(slotId)).isEqualTo(1);
    assertThat(count("reservation")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("슬롯이 시작된 뒤에도 내 활성 예약이 있으면 그 예약을 돌려준다")
  void returnsExistingHoldAfterSlotStarted() {
    Long slotId = insertSlot(tomorrowAt(10), 1);
    HoldResult first = reservationService.hold(userId, slotId);
    jdbcTemplate.update("UPDATE slot SET start_at = NOW(6) - INTERVAL 1 MINUTE");

    HoldResult second = reservationService.hold(userId, slotId);

    assertThat(second.created()).isFalse();
    assertThat(second.reservation()).isEqualTo(first.reservation());
  }

  @Test
  @DisplayName("같은 날 다른 슬롯에 활성 예약이 있으면 DAILY_LIMIT_EXCEEDED이고 다른 날은 잡을 수 있다")
  void limitsOneActiveReservationPerDate() {
    reservationService.hold(userId, insertSlot(tomorrowAt(10), 1));
    Long sameDateSlotId = insertSlot(tomorrowAt(20), 1);
    Long otherDateSlotId = insertSlot(tomorrowAt(10) + " + INTERVAL 1 DAY", 1);

    assertBusinessError(
        () -> reservationService.hold(userId, sameDateSlotId), ErrorCode.DAILY_LIMIT_EXCEEDED);

    assertThat(remaining(sameDateSlotId)).isEqualTo(1);
    assertThat(reservationService.hold(userId, otherDateSlotId).created()).isTrue();
  }

  @Test
  @DisplayName("같은 날 예약이 만료로 끝났으면 다시 잡을 수 있다")
  void ignoresClosedReservations() {
    Long slotId = insertSlot(tomorrowAt(10), 1);
    reservationService.hold(userId, slotId);
    jdbcTemplate.update("UPDATE reservation SET status = 'EXPIRED', close_reason = 'TIMEOUT'");
    jdbcTemplate.update("UPDATE slot SET remaining = 1");

    assertThat(reservationService.hold(userId, slotId).created()).isTrue();
  }

  @Test
  @DisplayName("이미 시작한 슬롯이면 INVALID_STATE, 1분 뒤 시작하는 슬롯이면 잡을 수 있다 (DB 시각 기준)")
  void rejectsStartedSlot() {
    Long startedSlotId = insertSlot("NOW(6) - INTERVAL 1 MINUTE", 1);
    Long upcomingSlotId = insertSlot("NOW(6) + INTERVAL 1 MINUTE", 1);

    assertBusinessError(
        () -> reservationService.hold(userId, startedSlotId), ErrorCode.INVALID_STATE);

    assertThat(remaining(startedSlotId)).isEqualTo(1);
    assertThat(reservationService.hold(userId, upcomingSlotId).created()).isTrue();
  }

  @Test
  @DisplayName("운영 중이 아닌 슬롯이면 INVALID_STATE다")
  void rejectsInactiveSlot() {
    Long slotId = insertSlot(tomorrowAt(10), 1);
    jdbcTemplate.update("UPDATE slot SET status = 'INACTIVE'");

    assertBusinessError(() -> reservationService.hold(userId, slotId), ErrorCode.INVALID_STATE);

    assertThat(remaining(slotId)).isEqualTo(1);
  }

  @Test
  @DisplayName("없는 슬롯이면 NOT_FOUND, 없는 사용자면 UNAUTHORIZED다")
  void rejectsUnknownSlotOrUser() {
    Long slotId = insertSlot(tomorrowAt(10), 1);

    assertBusinessError(() -> reservationService.hold(userId, slotId + 1000), ErrorCode.NOT_FOUND);
    assertBusinessError(
        () -> reservationService.hold(otherUserId + 1000, slotId), ErrorCode.UNAUTHORIZED);
  }

  @Test
  @DisplayName("마감이면 SLOT_FULL과 WAITING인 대기 인원을 주고 아무것도 남기지 않는다")
  void reportsWaitingCountWhenFull() {
    Long slotId = insertSlot(tomorrowAt(10), 1);
    reservationService.hold(otherUserId, slotId);
    insertWaitlist(insertUser("wait-1@example.com"), slotId, "WAITING");
    insertWaitlist(insertUser("wait-2@example.com"), slotId, "WAITING");
    insertWaitlist(insertUser("wait-3@example.com"), slotId, "CANCELLED");

    assertThatThrownBy(() -> reservationService.hold(userId, slotId))
        .isInstanceOfSatisfying(
            BusinessException.class,
            error -> {
              assertThat(error.getErrorCode()).isEqualTo(ErrorCode.SLOT_FULL);
              assertThat(error.getData()).isEqualTo(new SlotFullData(2));
            });

    assertThat(remaining(slotId)).isZero();
    assertThat(count("reservation")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("예약 번호가 겹치면 같은 트랜잭션에서 새 번호로 다시 시도해 커밋한다")
  void retriesWithNewNumberOnCollision() {
    Long slotId = insertSlot(tomorrowAt(10), 2);
    doReturn("FP-0102-0001", "FP-0102-0001", "FP-0102-0001", "FP-0102-0002")
        .when(reservationNoGenerator)
        .next();
    reservationService.hold(otherUserId, slotId);

    HoldResult result = reservationService.hold(userId, slotId);

    assertThat(result.created()).isTrue();
    assertThat(result.reservation().reservationNo()).isEqualTo("FP-0102-0002");
    verify(reservationNoGenerator, times(4)).next();
    assertThat(remaining(slotId)).isZero();
    assertThat(count("reservation")).isEqualTo(2);
    assertThat(count("status_history")).isEqualTo(2);
  }

  @Test
  @DisplayName("재시도 횟수를 다 써도 번호가 겹치면 예외를 던지고 자리 차감도 되돌린다")
  void rollsBackWhenRetriesAreExhausted() {
    Long slotId = insertSlot(tomorrowAt(10), 2);
    doReturn("FP-0102-0001").when(reservationNoGenerator).next();
    reservationService.hold(otherUserId, slotId);

    assertThatThrownBy(() -> reservationService.hold(userId, slotId))
        .isInstanceOf(DuplicateKeyException.class);

    verify(reservationNoGenerator, times(1 + HeldReservationInserter.MAX_ATTEMPTS)).next();
    assertThat(remaining(slotId)).isEqualTo(1);
    assertThat(count("reservation")).isEqualTo(1);
    assertThat(count("status_history")).isEqualTo(1);
  }

  @Test
  @DisplayName("예약 번호가 아닌 다른 UNIQUE를 위반하면 재시도하지 않고 그대로 던진다")
  void doesNotRetryOtherConstraintViolations() {
    Long slotId = insertSlot(tomorrowAt(10), 2);
    doReturn("FP-0102-0001", "FP-0102-0002").when(reservationNoGenerator).next();
    reservationService.hold(userId, slotId);

    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> heldReservationInserter.insert(userId, slotId)))
        .isInstanceOf(DuplicateKeyException.class)
        .hasMessageContaining("uk_reservation_active");

    verify(reservationNoGenerator, times(2)).next();
  }

  private static void assertBusinessError(ThrowingCallable call, ErrorCode expected) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            BusinessException.class, error -> assertThat(error.getErrorCode()).isEqualTo(expected));
  }

  /** 내일 그 시각을 뜻하는 SQL 식. */
  private static String tomorrowAt(int hour) {
    return "TIMESTAMP(CURDATE()) + INTERVAL 1 DAY + INTERVAL " + hour + " HOUR";
  }

  private Long insertUser(String email) {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** startAt은 SQL 식이다. 슬롯 시각도 DB 시각 기준으로 만든다. */
  private Long insertSlot(String startAt, int capacity) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, ?, ?, ?)".formatted(startAt),
        spaceId,
        PRICE,
        capacity,
        capacity);
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM slot", Long.class);
  }

  private void insertWaitlist(Long waitingUserId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, ?)",
        waitingUserId,
        slotId,
        status);
  }

  private int remaining(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining FROM slot WHERE id = ?", Integer.class, slotId);
  }

  private int count(String table) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
  }

  /** 드라이버의 시간대 변환을 거치지 않도록 문자열로 읽는다. */
  private LocalDateTime dbTime(String sql) {
    String value = jdbcTemplate.queryForObject("SELECT CAST((" + sql + ") AS CHAR)", String.class);
    return LocalDateTime.parse(value.replace(' ', 'T'));
  }
}
