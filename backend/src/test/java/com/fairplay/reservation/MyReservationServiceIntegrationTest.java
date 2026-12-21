package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.payment.domain.PaymentStatus;
import com.fairplay.reservation.domain.CloseReason;
import com.fairplay.reservation.domain.ReservationStatus;
import com.fairplay.reservation.domain.ReservationType;
import com.fairplay.reservation.dto.MyReservationListResponse;
import com.fairplay.reservation.dto.MyReservationListResponse.Counts;
import com.fairplay.reservation.dto.MyReservationResponse;
import com.fairplay.reservation.dto.ReservationTab;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

/** 슬롯 시각과 기한은 DB 시각 기준으로 만들고, 실행이 느려도 흔들리지 않게 경계에서 30분 이상 떨어뜨린다. */
@SpringBootTest
@Import({
  TestcontainersConfiguration.class,
  MyReservationServiceIntegrationTest.FixedClockConfig.class
})
class MyReservationServiceIntegrationTest {

  private static final int PRICE = 6000;
  private static final String IN_USE = "NOW(6) - INTERVAL 1 HOUR";
  private static final String TOMORROW = "NOW(6) + INTERVAL 1 DAY";
  private static final String YESTERDAY = "NOW(6) - INTERVAL 1 DAY";
  private static final String VALID_EXPIRY = "NOW(6) + INTERVAL 1 HOUR";
  private static final String PASSED_EXPIRY = "NOW(6) - INTERVAL 30 MINUTE";

  /** 앱 시계를 2020년으로 고정한다. 앱 시계로 이용 종료를 판정하면 끝난 예약도 예정으로 나와 테스트가 실패한다. */
  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClockConfig {

    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(Instant.parse("2020-01-01T15:30:00Z"), ClockConfig.SEOUL);
    }
  }

  @Autowired MyReservationService myReservationService;
  @Autowired JdbcTemplate jdbcTemplate;

  private Long userId;
  private Long otherUserId;
  private Long facilityId;
  private Long spaceId;
  private int sequence;

  @BeforeEach
  void setUp() {
    for (String table :
        List.of("payment", "reservation", "waitlist", "slot", "space", "facility", "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
    userId = insertUser("my-1@example.com");
    otherUserId = insertUser("my-2@example.com");
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('my-test', '테스트 시설', '중구', 37.5, 127.0, 'PAID', '2026-12-01')");
    facilityId = lastId("facility");
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "VALUES (?, '테니스장1', 1, '테니스장', 'MY-TEST')",
        facilityId);
    spaceId = lastId("space");
  }

  @Test
  @DisplayName("예약이 없으면 두 탭 모두 건수 0과 빈 목록이다")
  void returnsEmpty() {
    for (ReservationTab tab : ReservationTab.values()) {
      MyReservationListResponse response = myReservationService.getMyReservations(userId, tab);

      assertThat(response.counts()).isEqualTo(new Counts(0, 0));
      assertThat(response.items()).isEmpty();
    }
  }

  @Test
  @DisplayName("이용 중인 CONFIRMED는 예정, 이용이 끝난 CONFIRMED는 지난 탭이다 (DB 시각 기준)")
  void splitsConfirmedByEndTime() {
    Long inUse = insertReservation(userId, insertSlot(IN_USE), "CONFIRMED");
    Long finished =
        insertReservation(userId, insertSlot("NOW(6) - INTERVAL 150 MINUTE"), "CONFIRMED");

    assertTabs(List.of(inUse), List.of(finished));
  }

  @Test
  @DisplayName("HELD는 이용이 시작됐거나 끝났거나 결제 기한이 지났어도 HELD 상태로 예정 탭에 남는다")
  void keepsHeldInUpcoming() {
    Long expiryPassed = insertHeld(userId, insertSlot(TOMORROW), PASSED_EXPIRY);
    Long started = insertHeld(userId, insertSlot(IN_USE), "NOW(6) + INTERVAL 1 HOUR");
    Long finished = insertHeld(userId, insertSlot(YESTERDAY), "NOW(6) + INTERVAL 2 HOUR");

    assertTabs(List.of(expiryPassed, started, finished), List.of());
    assertThat(items(ReservationTab.UPCOMING))
        .extracting(MyReservationResponse::status)
        .containsOnly(ReservationStatus.HELD);
  }

  @Test
  @DisplayName("CANCELLED와 EXPIRED는 이용일이 미래여도 지난 탭이고 종료 사유를 준다")
  void putsClosedInPast() {
    Long cancelled =
        insertClosed(insertSlot("NOW(6) + INTERVAL 3 DAY"), "CANCELLED", "USER_CANCEL");
    Long timedOut = insertClosed(insertSlot("NOW(6) + INTERVAL 2 DAY"), "EXPIRED", "TIMEOUT");
    Long abandoned = insertClosed(insertSlot("NOW(6) + INTERVAL 1 DAY"), "EXPIRED", "ABANDONED");

    assertTabs(List.of(), List.of(cancelled, timedOut, abandoned));
    assertThat(items(ReservationTab.PAST))
        .extracting(MyReservationResponse::closeReason)
        .containsExactly(CloseReason.USER_CANCEL, CloseReason.TIMEOUT, CloseReason.ABANDONED);
  }

  @Test
  @DisplayName("예정 탭은 HELD를 결제 기한순으로 먼저, CONFIRMED를 이용 일시순으로 준다")
  void sortsUpcoming() {
    Long confirmedLater =
        insertReservation(userId, insertSlot("NOW(6) + INTERVAL 5 DAY"), "CONFIRMED");
    Long confirmedSooner = insertReservation(userId, insertSlot(TOMORROW), "CONFIRMED");
    // 이용 일시는 기한과 반대 순서다
    Long heldLater =
        insertHeld(userId, insertSlot("NOW(6) + INTERVAL 2 DAY"), "NOW(6) + INTERVAL 8 HOUR");
    Long heldSooner =
        insertHeld(userId, insertSlot("NOW(6) + INTERVAL 6 DAY"), "NOW(6) + INTERVAL 4 HOUR");

    assertThat(ids(ReservationTab.UPCOMING))
        .containsExactly(heldSooner, heldLater, confirmedSooner, confirmedLater);
  }

  @Test
  @DisplayName("예정 탭에서 기한이나 이용 일시가 같으면 먼저 만든 예약이 앞이다")
  void breaksUpcomingTiesById() {
    String sameExpiry = "'2099-01-01 10:00:00'";
    String sameStart = "'2099-02-01 10:00:00'";
    Long firstHeld = insertHeld(userId, insertSlot("NOW(6) + INTERVAL 9 DAY"), sameExpiry);
    Long secondHeld = insertHeld(userId, insertSlot("NOW(6) + INTERVAL 8 DAY"), sameExpiry);
    Long firstConfirmed = insertReservation(userId, insertSlot(sameStart), "CONFIRMED");
    Long secondConfirmed =
        insertReservation(userId, insertSlot(insertSpace(), sameStart), "CONFIRMED");

    assertThat(ids(ReservationTab.UPCOMING))
        .containsExactly(firstHeld, secondHeld, firstConfirmed, secondConfirmed);
  }

  @Test
  @DisplayName("지난 탭은 상태와 관계없이 이용 일시가 최근인 순이고, 같으면 나중에 만든 예약이 앞이다")
  void sortsPast() {
    Long middleSlotId = insertSlot("NOW(6) - INTERVAL 3 DAY");
    Long middleFirst = insertClosed(middleSlotId, "CANCELLED", "USER_CANCEL");
    Long newest = insertClosed(insertSlot(TOMORROW), "EXPIRED", "TIMEOUT");
    Long middleSecond = insertReservation(userId, middleSlotId, "CONFIRMED");
    Long oldest = insertReservation(userId, insertSlot("NOW(6) - INTERVAL 9 DAY"), "CONFIRMED");

    assertThat(ids(ReservationTab.PAST)).containsExactly(newest, middleSecond, middleFirst, oldest);
  }

  @Test
  @DisplayName("건수는 어느 탭을 조회해도 같고 합이 내 전체 예약 수와 같다")
  void countsBothTabs() {
    insertHeld(userId, insertSlot(TOMORROW), VALID_EXPIRY);
    insertReservation(userId, insertSlot(IN_USE), "CONFIRMED");
    insertReservation(userId, insertSlot(YESTERDAY), "CONFIRMED");
    insertClosed(insertSlot("NOW(6) + INTERVAL 2 DAY"), "CANCELLED", "USER_CANCEL");
    insertClosed(insertSlot("NOW(6) + INTERVAL 3 DAY"), "EXPIRED", "TIMEOUT");

    MyReservationListResponse upcoming =
        myReservationService.getMyReservations(userId, ReservationTab.UPCOMING);
    MyReservationListResponse past =
        myReservationService.getMyReservations(userId, ReservationTab.PAST);

    assertThat(upcoming.counts()).isEqualTo(new Counts(2, 3)).isEqualTo(past.counts());
    assertThat(upcoming.items()).hasSize(2);
    assertThat(past.items()).hasSize(3);
  }

  @Test
  @DisplayName("다른 사용자의 예약과 결제는 목록과 건수에 섞이지 않는다")
  void excludesOtherUsers() {
    Long mySlotId = insertSlot(TOMORROW);
    Long mine = insertHeld(userId, mySlotId, VALID_EXPIRY);
    Long minePast = insertReservation(userId, insertSlot(YESTERDAY), "CONFIRMED");
    Long others = insertReservation(otherUserId, mySlotId, "CONFIRMED");
    insertPayment(others, "REFUNDED", PRICE);
    insertPayment(others, "APPROVED", PRICE);
    insertReservation(otherUserId, insertSlot("NOW(6) - INTERVAL 2 DAY"), "CONFIRMED");

    assertTabs(List.of(mine), List.of(minePast));
    MyReservationResponse item = items(ReservationTab.UPCOMING).get(0);
    assertThat(item.latestPaymentStatus()).isNull();
    assertThat(item.refunded()).isFalse();
  }

  @Test
  @DisplayName("항목에 예약·슬롯·시설 값을 담고 시각은 DB 값 그대로 +09:00으로 준다")
  void mapsAllFields() {
    Long slotId = insertSlot("'2099-03-01 18:00:00'");
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, 'OFFERED')", userId, slotId);
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES ('FP-0301-0001', ?, ?, 'SUCCESSION', ?, '2099-03-01 15:20:30', 'HELD')",
        userId,
        slotId,
        lastId("waitlist"));

    MyReservationResponse item = items(ReservationTab.UPCOMING).get(0);

    assertThat(item.reservationId()).isEqualTo(lastId("reservation"));
    assertThat(item.reservationNo()).isEqualTo("FP-0301-0001");
    assertThat(item.type()).isEqualTo(ReservationType.SUCCESSION);
    assertThat(item.status()).isEqualTo(ReservationStatus.HELD);
    assertSeoulTime(item.expiresAt(), "2099-03-01T15:20:30");
    assertThat(item.closeReason()).isNull();
    assertThat(item.slot().slotId()).isEqualTo(slotId);
    assertThat(item.slot().facilityId()).isEqualTo(facilityId);
    assertThat(item.slot().facilityName()).isEqualTo("테스트 시설");
    assertThat(item.slot().spaceName()).isEqualTo("테니스장1");
    assertSeoulTime(item.slot().startAt(), "2099-03-01T18:00:00");
    assertSeoulTime(item.slot().endAt(), "2099-03-01T20:00:00");
    assertThat(item.slot().price()).isEqualTo(PRICE);
  }

  @Test
  @DisplayName("결제가 없으면 결제 상태와 환불 금액이 null이고 환불 여부는 false다")
  void returnsNullWithoutPayment() {
    insertHeld(userId, insertSlot(TOMORROW), VALID_EXPIRY);

    assertPayment(ReservationTab.UPCOMING, null, false, null);
  }

  @Test
  @DisplayName("결제를 여러 번 시도해도 예약은 한 번만 나오고 결제 상태는 마지막 결제의 것이다")
  void returnsLatestPaymentStatus() {
    Long reservationId = insertHeld(userId, insertSlot(TOMORROW), VALID_EXPIRY);
    insertPayment(reservationId, "FAILED", PRICE);
    insertPayment(reservationId, "FAILED", PRICE);
    insertPayment(reservationId, "PENDING", PRICE);

    assertTabs(List.of(reservationId), List.of());
    assertPayment(ReservationTab.UPCOMING, PaymentStatus.PENDING, false, null);
  }

  @Test
  @DisplayName("취소로 환불했으면 환불 여부와 결제 금액을 준다")
  void returnsRefundOfCancelled() {
    Long reservationId = insertClosed(insertSlot(TOMORROW), "CANCELLED", "USER_CANCEL");
    insertPayment(reservationId, "FAILED", PRICE);
    // 슬롯 가격이 아니라 실제 결제 금액을 주는지 구분한다
    insertPayment(reservationId, "REFUNDED", 4500);

    assertPayment(ReservationTab.PAST, PaymentStatus.REFUNDED, true, 4500);
  }

  @Test
  @DisplayName("기한이 지난 뒤 승인되어 환불했으면 EXPIRED 예약에도 환불을 준다")
  void returnsRefundOfLateApproval() {
    Long reservationId = insertClosed(insertSlot(TOMORROW), "EXPIRED", "TIMEOUT");
    insertPayment(reservationId, "REFUNDED", PRICE);

    assertPayment(ReservationTab.PAST, PaymentStatus.REFUNDED, true, PRICE);
    assertThat(items(ReservationTab.PAST).get(0).closeReason()).isEqualTo(CloseReason.TIMEOUT);
  }

  @Test
  @DisplayName("환불 뒤에 실패한 결제가 있어도 환불을 놓치지 않는다")
  void keepsRefundBeforeFailedPayment() {
    Long reservationId = insertClosed(insertSlot(TOMORROW), "EXPIRED", "TIMEOUT");
    insertPayment(reservationId, "REFUNDED", PRICE);
    insertPayment(reservationId, "FAILED", PRICE);

    assertTabs(List.of(), List.of(reservationId));
    assertPayment(ReservationTab.PAST, PaymentStatus.FAILED, true, PRICE);
  }

  @Test
  @DisplayName("0원을 환불했으면 환불 여부는 true이고 금액은 0이다")
  void distinguishesZeroRefund() {
    Long reservationId = insertClosed(insertSlot(TOMORROW), "CANCELLED", "USER_CANCEL");
    insertPayment(reservationId, "REFUNDED", 0);

    assertPayment(ReservationTab.PAST, PaymentStatus.REFUNDED, true, 0);
  }

  /** 두 탭의 목록과 건수를 함께 확인한다. */
  private void assertTabs(List<Long> upcomingIds, List<Long> pastIds) {
    assertThat(ids(ReservationTab.UPCOMING)).as("예정 탭").isEqualTo(upcomingIds);
    assertThat(ids(ReservationTab.PAST)).as("지난 탭").isEqualTo(pastIds);
    for (ReservationTab tab : ReservationTab.values()) {
      assertThat(myReservationService.getMyReservations(userId, tab).counts())
          .isEqualTo(new Counts(upcomingIds.size(), pastIds.size()));
    }
  }

  private void assertPayment(
      ReservationTab tab, PaymentStatus latestStatus, boolean refunded, Integer refundAmount) {
    List<MyReservationResponse> items = items(tab);
    assertThat(items).hasSize(1);
    assertThat(items.get(0).latestPaymentStatus()).isEqualTo(latestStatus);
    assertThat(items.get(0).refunded()).isEqualTo(refunded);
    assertThat(items.get(0).refundAmount()).isEqualTo(refundAmount);
  }

  private static void assertSeoulTime(OffsetDateTime actual, String expected) {
    assertThat(actual.toLocalDateTime()).isEqualTo(LocalDateTime.parse(expected));
    assertThat(actual.getOffset()).isEqualTo(ZoneOffset.ofHours(9));
  }

  private List<MyReservationResponse> items(ReservationTab tab) {
    return myReservationService.getMyReservations(userId, tab).items();
  }

  private List<Long> ids(ReservationTab tab) {
    return items(tab).stream().map(MyReservationResponse::reservationId).toList();
  }

  private Long insertUser(String email) {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return lastId("users");
  }

  private Long insertSpace() {
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "VALUES (?, '테니스장2', 2, '테니스장', 'MY-TEST-2')",
        facilityId);
    return lastId("space");
  }

  private Long insertSlot(String startAt) {
    return insertSlot(spaceId, startAt);
  }

  /** startAt은 SQL 식이다. 이용 시간은 2시간이다. */
  private Long insertSlot(Long slotSpaceId, String startAt) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, ?, 10, 5)".formatted(startAt),
        slotSpaceId,
        PRICE);
    return lastId("slot");
  }

  private Long insertHeld(Long ownerId, Long slotId, String expiresAt) {
    return insertReservation(ownerId, slotId, expiresAt, "HELD", null);
  }

  private Long insertReservation(Long ownerId, Long slotId, String status) {
    return insertReservation(ownerId, slotId, PASSED_EXPIRY, status, null);
  }

  private Long insertClosed(Long slotId, String status, String closeReason) {
    return insertReservation(userId, slotId, PASSED_EXPIRY, status, closeReason);
  }

  /** expiresAt은 SQL 식이다. */
  private Long insertReservation(
      Long ownerId, Long slotId, String expiresAt, String status, String closeReason) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status, close_reason) "
            + "VALUES (?, ?, ?, 'NORMAL', %s, ?, ?)".formatted(expiresAt),
        "FP-TEST-%04d".formatted(++sequence),
        ownerId,
        slotId,
        status,
        closeReason);
    return lastId("reservation");
  }

  private void insertPayment(Long reservationId, String status, int amount) {
    jdbcTemplate.update(
        "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) "
            + "VALUES (?, ?, 'APPROVE', ?, ?)",
        reservationId,
        "my-test-" + ++sequence,
        amount,
        status);
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
