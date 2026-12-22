package com.fairplay.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.event.payload.OfferExpiredPayload;
import com.fairplay.event.payload.ReservationCancelledPayload;
import com.fairplay.reservation.ReservationExpiryService;
import com.fairplay.reservation.ReservationService;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 확정 취소(ReservationCancelled) → 대기 1순위 자동 배정 (#70)과 승계 만료(OfferExpired) → 다음 순번 배정 (#71). docs/events.md,
 * docs/erd.md "1순위 찾기".
 *
 * <p>실제 취소({@link ReservationService#cancel})와 실제 만료({@link ReservationExpiryService#expire})로 이벤트를 만든다. 한 테스트만 Kafka로 발행·소비까지 하고, 나머지는 같은 eventId로
 * {@link InboxService}를 직접 불러 처리 결과를 본다. 스케줄링은 꺼져 있어 직접 부르지 않으면 발행되지 않는다.
 *
 * <p>커밋·롤백 결과를 확인하므로 테스트 메서드에 @Transactional을 붙이지 않는다. 리스너가 도는 컨텍스트라 다른 테스트와 나눠 쓰지 않는다.
 */
@SpringBootTest(properties = "spring.kafka.listener.auto-startup=true")
@Import(TestcontainersConfiguration.class)
@DirtiesContext
class SuccessionIntegrationTest {

  private static final String FACILITY_NAME = "응봉공원 테니스장";
  private static final String DAY_AFTER_10 =
      "TIMESTAMP(CURDATE()) + INTERVAL 1 DAY + INTERVAL 10 HOUR";
  private static final String DAY_AFTER_14 =
      "TIMESTAMP(CURDATE()) + INTERVAL 1 DAY + INTERVAL 14 HOUR";
  private static final String TWO_DAYS_AFTER_10 =
      "TIMESTAMP(CURDATE()) + INTERVAL 2 DAY + INTERVAL 10 HOUR";

  @Autowired ReservationService reservationService;
  @Autowired ReservationExpiryService reservationExpiryService;
  @Autowired InboxService inboxService;
  @Autowired OutboxPoller outboxPoller;
  @Autowired TransactionTemplate transactionTemplate;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired KafkaListenerEndpointRegistry listenerRegistry;

  private Long spaceId;
  private int sequence;

  @BeforeEach
  void setUp() {
    deleteAll();
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at) "
            + "VALUES ('succession-test', ?, '성동구', 37.5, 127.0, 'PAID', '2026-12-01')",
        FACILITY_NAME);
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id) "
            + "SELECT id, '테니스장1', 1, '테니스장', 'SUCC-TEST' FROM facility");
    spaceId = jdbcTemplate.queryForObject("SELECT id FROM space", Long.class);
  }

  /** 정합성 검사 뒤에, 다음 테스트가 깨끗한 상태에서 시작하게 행을 남기지 않는다. */
  @AfterEach
  void tearDown() {
    try {
      assertConsistencyQueriesReturnNoRows();
    } finally {
      deleteAll();
    }
  }

  @Test
  @DisplayName("대기 3명인 슬롯에서 확정 취소하면 Kafka로 소비해 5초 안에 1순위만 OFFERED, 승계 HELD 1건, 승계 대기 자리 0이 된다")
  void assignsFirstThroughKafkaWithinFiveSeconds() {
    awaitStableAssignment();
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, "WAITING", 30);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 20);
    Long third = insertWaitlist(insertUser(), slotId, "WAITING", 10);

    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();
    outboxPoller.publishPending();

    await().atMost(Duration.ofSeconds(5)).until(() -> inboxCount(eventId) == 1);

    assertThat(waitlistStatuses(first, second, third))
        .containsExactly("OFFERED", "WAITING", "WAITING");
    assertThat(row("waitlist", first).get("offered_at")).isNotNull();
    assertThat(row("waitlist", first).get("closed_at")).isNull();
    Long successionId = onlySuccessionId(slotId);
    assertSuccessionHeld(successionId, firstUserId, slotId, first);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(count("SELECT COUNT(*) FROM payment WHERE reservation_id = ?", successionId))
        .isZero();

    assertThat(eventHistories(eventId))
        .containsExactlyInAnyOrder(
            List.of("WAITLIST", first, "WAITING", "OFFERED"),
            List.of("RESERVATION", successionId, "", "HELD"));

    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(firstUserId, "OFFERED", successionId),
            List.of(cancellerId, "HANDED_OVER", cancelledId));
    assertThat(notificationBody("OFFERED"))
        .startsWith(FACILITY_NAME + " · ")
        .endsWith(" · 10분 안에 결제하세요");
  }

  @Test
  @DisplayName("같은 eventId를 두 번 처리하면 배정·알림·이력은 한 번만 남는다")
  void processesSameEventOnce() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long first = insertWaitlist(insertUser(), slotId, "WAITING", 20);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    process(eventId, slotId, cancelledId);
    process(eventId, slotId, cancelledId);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatuses(first, second)).containsExactly("OFFERED", "WAITING");
    assertThat(count("SELECT COUNT(*) FROM reservation WHERE type = 'SUCCESSION'")).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistories(eventId)).hasSize(2);
    assertThat(notifications()).hasSize(2);
  }

  @Test
  @DisplayName("대기자가 없으면 자리를 일반 예약으로 열어(remaining 1, pending 0) 슬롯 이력 1행을 남기고 HANDED_OVER 알림은 없다")
  void opensSlotWhenNoWaiting() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    // 끝난 대기와 다른 슬롯의 대기는 대상이 아니다
    for (String closed : List.of("ASSIGNED", "OFFER_EXPIRED", "SKIPPED_LIMIT", "CANCELLED")) {
      insertWaitlist(insertUser(), slotId, closed, 10);
    }
    Long otherSlotId = insertSlot(DAY_AFTER_14, 6000, 0, 0);
    insertConfirmed(insertUser(), otherSlotId);
    Long otherWaiting = insertWaitlist(insertUser(), otherSlotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    process(eventId, slotId, cancelledId);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(count("SELECT COUNT(*) FROM reservation WHERE type = 'SUCCESSION'")).isZero();
    assertThat(waitlistStatuses(otherWaiting)).containsExactly("WAITING");
    assertThat(eventHistories(eventId)).containsExactly(slotOpened(slotId));
    assertThat(exhaustedReasons(eventId)).containsExactly("WAITLIST_EXHAUSTED");
    assertThat(slotCounters(otherSlotId)).containsExactly(0, 0);
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName("대기자가 없어 연 자리는 다른 사용자가 일반 임시 예약으로 잡을 수 있고, 승계 대기 자리가 남지 않는다(⑥)")
  void openedSlotCanBeHeldByAnotherUser() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    reservationService.cancel(cancellerId, cancelledId);
    process(onlyOutboxEventId(), slotId, cancelledId);
    // ⑥은 1분 넘게 남은 승계 대기 자리를 본다. updated_at을 과거로 돌려도 pending이 0이라 걸리지 않아야 한다
    jdbcTemplate.update(
        "UPDATE slot SET updated_at = NOW(6) - INTERVAL 2 MINUTE WHERE id = ?", slotId);
    assertThat(stalePendingSlots()).isEmpty();

    Long otherUserId = insertUser();
    var result = reservationService.hold(otherUserId, slotId);

    assertThat(result.created()).isTrue();
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(
            count(
                "SELECT COUNT(*) FROM reservation WHERE user_id = ? AND slot_id = ? "
                    + "AND type = 'NORMAL' AND status = 'HELD'",
                otherUserId,
                slotId))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("대기자 없음으로 같은 eventId를 두 번 처리하면 자리는 한 번만 열리고 슬롯 이력도 1행이다")
  void opensSlotOnceForSameEvent() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    process(eventId, slotId, cancelledId);
    process(eventId, slotId, cancelledId);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(eventHistories(eventId)).containsExactly(slotOpened(slotId));
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName("운영 중지(INACTIVE) 슬롯도 대기자가 없으면 똑같이 열고 이력의 from·to는 INACTIVE다")
  void opensInactiveSlotWhenNoWaiting() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    reservationService.cancel(cancellerId, cancelledId);
    jdbcTemplate.update("UPDATE slot SET status = 'INACTIVE' WHERE id = ?", slotId);
    UUID eventId = onlyOutboxEventId();

    process(eventId, slotId, cancelledId);

    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(eventHistories(eventId))
        .containsExactly(List.of("SLOT", slotId, "INACTIVE", "INACTIVE"));
  }

  @Test
  @DisplayName("승계 대기 자리가 이미 0이면(자리 수 어긋남) 예외로 전부 롤백해 inbox도 이력도 남지 않는다")
  void rollsBackWhenNoPendingToRelease() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();
    // 자리 수가 어긋난 상태를 직접 만든다
    jdbcTemplate.update(
        "UPDATE slot SET pending_assignment = 0, remaining = 1 WHERE id = ?", slotId);

    assertThatThrownBy(() -> process(eventId, slotId, cancelledId))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("no pending assignment to release");

    assertThat(inboxCount(eventId)).isZero();
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(eventHistories(eventId)).isEmpty();
    // ④(처리되지 않은 이벤트)는 1분 뒤에만 보므로 tearDown 검사에 걸리지 않는다
  }

  @ParameterizedTest
  @ValueSource(strings = {"HELD", "CONFIRMED"})
  @DisplayName("1순위가 같은 날 진행 중 예약이 있으면 SKIPPED_LIMIT로 넘기고 2순위가 OFFERED다")
  void skipsFirstWithReservationOnSameDate(String otherStatus) {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long sameDaySlotId = insertSlot(DAY_AFTER_14, 6000, 0, 0);
    insertReservation(firstUserId, sameDaySlotId, otherStatus);
    Long first = insertWaitlist(firstUserId, slotId, "WAITING", 30);
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId, "WAITING", 20);
    Long third = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    process(eventId, slotId, cancelledId);

    assertThat(waitlistStatuses(first, second, third))
        .containsExactly("SKIPPED_LIMIT", "OFFERED", "WAITING");
    assertThat(row("waitlist", first).get("closed_at")).isNotNull();
    assertThat(row("waitlist", first).get("active_flag")).isNull();
    Long successionId = onlySuccessionId(slotId);
    assertSuccessionHeld(successionId, secondUserId, slotId, second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistories(eventId))
        .containsExactlyInAnyOrder(
            List.of("WAITLIST", first, "WAITING", "SKIPPED_LIMIT"),
            List.of("WAITLIST", second, "WAITING", "OFFERED"),
            List.of("RESERVATION", successionId, "", "HELD"));
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(secondUserId, "OFFERED", successionId),
            List.of(cancellerId, "HANDED_OVER", cancelledId));
  }

  @Test
  @DisplayName("대기자 모두 같은 날 예약이 있으면 모두 SKIPPED_LIMIT이고 배정·HANDED_OVER 없이 자리를 일반 예약으로 연다")
  void skipsAllWhenEveryoneHasReservationOnSameDate() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long sameDaySlotId = insertSlot(DAY_AFTER_14, 6000, 2, 0);
    Long firstUserId = insertUser();
    Long secondUserId = insertUser();
    insertConfirmed(firstUserId, sameDaySlotId);
    insertConfirmed(secondUserId, sameDaySlotId);
    jdbcTemplate.update("UPDATE slot SET remaining = 0 WHERE id = ?", sameDaySlotId);
    Long first = insertWaitlist(firstUserId, slotId, "WAITING", 20);
    Long second = insertWaitlist(secondUserId, slotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    process(eventId, slotId, cancelledId);

    assertThat(waitlistStatuses(first, second)).containsExactly("SKIPPED_LIMIT", "SKIPPED_LIMIT");
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(count("SELECT COUNT(*) FROM reservation WHERE type = 'SUCCESSION'")).isZero();
    assertThat(eventHistories(eventId))
        .containsExactly(
            List.of("WAITLIST", first, "WAITING", "SKIPPED_LIMIT"),
            List.of("WAITLIST", second, "WAITING", "SKIPPED_LIMIT"),
            slotOpened(slotId));
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName("1순위의 다른 날 예약은 한도에 걸리지 않아 1순위가 OFFERED다")
  void ignoresReservationOnOtherDate() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long firstUserId = insertUser();
    insertConfirmed(firstUserId, insertSlot(TWO_DAYS_AFTER_10, 6000, 0, 0));
    Long first = insertWaitlist(firstUserId, slotId, "WAITING", 20);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);

    process(onlyOutboxEventId(), slotId, cancelledId);

    assertThat(waitlistStatuses(first, second)).containsExactly("OFFERED", "WAITING");
  }

  @Test
  @DisplayName("앞 순번이 대기를 취소했으면 건너뛰고 그 다음 WAITING이 OFFERED다")
  void skipsCancelledWaitlistAhead() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long cancelledWaitlist = insertWaitlist(insertUser(), slotId, "CANCELLED", 30);
    Long first = insertWaitlist(insertUser(), slotId, "WAITING", 20);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);

    process(onlyOutboxEventId(), slotId, cancelledId);

    assertThat(waitlistStatuses(cancelledWaitlist, first, second))
        .containsExactly("CANCELLED", "OFFERED", "WAITING");
  }

  @Test
  @DisplayName("등록 시각이 같으면 id가 작은 대기가 1순위다")
  void ordersByIdWhenCreatedAtIsSame() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long first = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    jdbcTemplate.update(
        "UPDATE waitlist SET created_at = ? WHERE id = ?",
        row("waitlist", first).get("created_at"),
        second);
    assertThat(row("waitlist", first).get("created_at"))
        .isEqualTo(row("waitlist", second).get("created_at"));
    reservationService.cancel(cancellerId, cancelledId);

    process(onlyOutboxEventId(), slotId, cancelledId);

    assertThat(waitlistStatuses(first, second)).containsExactly("OFFERED", "WAITING");
  }

  @Test
  @DisplayName("무료 슬롯이면 결제 없이 기한 10분의 승계 HELD를 만들고 예약 확정을 안내한다")
  void assignsFreeSlotWithAcceptanceDeadline() {
    Long slotId = insertSlot(DAY_AFTER_10, 0, 0, 0);
    Long cancellerId = insertUser();
    // 무료 예약은 결제 행이 없다
    Long cancelledId = insertConfirmed(cancellerId, slotId);
    Long firstUserId = insertUser();
    Long first = insertWaitlist(firstUserId, slotId, "WAITING", 10);
    reservationService.cancel(cancellerId, cancelledId);

    process(onlyOutboxEventId(), slotId, cancelledId);

    Long successionId = onlySuccessionId(slotId);
    assertSuccessionHeld(successionId, firstUserId, slotId, first);
    assertThat(count("SELECT COUNT(*) FROM payment")).isZero();
    assertThat(notificationBody("OFFERED"))
        .startsWith(FACILITY_NAME + " · ")
        .endsWith(" · 10분 안에 예약을 확정하세요");
  }

  @Test
  @DisplayName("잠금 전에 읽은 대기열에 없던 사람이 1순위가 되면 전부 롤백하고, 다시 처리하면 그 사람이 OFFERED다")
  void rollsBackWhenFirstWasNotLockedAndRetries() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long laterUserId = insertUser();
    Long later = insertWaitlist(laterUserId, slotId, "WAITING", 10);
    Long newcomerId = insertUser();
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    assertThatThrownBy(
            () ->
                transactionTemplate.executeWithoutResult(
                    status -> {
                      // 이 트랜잭션의 스냅샷을 먼저 고정한다
                      jdbcTemplate.queryForList("SELECT id FROM waitlist");
                      // 스냅샷 뒤에 다른 트랜잭션이 더 앞선 대기를 커밋한다
                      insertWaitlistInOtherTransaction(newcomerId, slotId, 60);
                      process(eventId, slotId, cancelledId);
                    }))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("first waiting user was not locked");

    Long newcomer =
        jdbcTemplate.queryForObject(
            "SELECT id FROM waitlist WHERE user_id = ?", Long.class, newcomerId);
    assertThat(inboxCount(eventId)).isZero();
    assertThat(waitlistStatuses(newcomer, later)).containsExactly("WAITING", "WAITING");
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    assertThat(eventHistories(eventId)).isEmpty();
    assertThat(notifications()).isEmpty();

    process(eventId, slotId, cancelledId);

    assertThat(waitlistStatuses(newcomer, later)).containsExactly("OFFERED", "WAITING");
    assertSuccessionHeld(onlySuccessionId(slotId), newcomerId, slotId, newcomer);
  }

  @Test
  @DisplayName("이벤트의 slotId가 취소된 예약의 슬롯과 다르면 예외로 롤백해 inbox도 남지 않는다")
  void rejectsSlotMismatch() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long cancellerId = insertUser();
    Long cancelledId = insertConfirmedWithPayment(cancellerId, slotId);
    Long first = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    Long otherSlotId = insertSlot(DAY_AFTER_14, 6000, 1, 0);
    reservationService.cancel(cancellerId, cancelledId);
    UUID eventId = onlyOutboxEventId();

    assertThatThrownBy(() -> process(eventId, otherSlotId, cancelledId))
        .isInstanceOf(IllegalStateException.class);

    // 정상 slotId로 다시 처리해 ④(처리되지 않은 이벤트)도 남기지 않는다
    assertThat(inboxCount(eventId)).isZero();
    assertThat(waitlistStatuses(first)).containsExactly("WAITING");
    process(eventId, slotId, cancelledId);
    assertThat(waitlistStatuses(first)).containsExactly("OFFERED");
  }

  // --- 승계 만료(OfferExpired) → 다음 순번 (#71) ---

  @Test
  @DisplayName(
      "1순위 승계 예약이 만료되면 Kafka로 소비해 5초 안에 2순위만 OFFERED, 새 승계 HELD 1건, 승계 대기 자리 0이 되고 HANDED_OVER는 없다")
  void assignsNextAfterOfferExpiredThroughKafkaWithinFiveSeconds() {
    awaitStableAssignment();
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long firstUserId = insertUser();
    ExpiredSuccession expired = insertExpiredSuccession(firstUserId, slotId);
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId, "WAITING", 20);
    Long third = insertWaitlist(insertUser(), slotId, "WAITING", 10);

    reservationExpiryService.expire(expired.reservationId());
    UUID eventId = onlyOutboxEventId();
    outboxPoller.publishPending();

    await().atMost(Duration.ofSeconds(5)).until(() -> inboxCount(eventId) == 1);

    assertThat(waitlistStatuses(expired.waitlistId(), second, third))
        .containsExactly("OFFER_EXPIRED", "OFFERED", "WAITING");
    Long successionId = heldSuccessionId(slotId);
    assertSuccessionHeld(successionId, secondUserId, slotId, second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistories(eventId))
        .containsExactlyInAnyOrder(
            List.of("RESERVATION", expired.reservationId(), "HELD", "EXPIRED"),
            List.of("WAITLIST", expired.waitlistId(), "OFFERED", "OFFER_EXPIRED"),
            List.of("WAITLIST", second, "WAITING", "OFFERED"),
            List.of("RESERVATION", successionId, "", "HELD"));
    assertThat(notifications())
        .containsExactlyInAnyOrder(
            List.of(firstUserId, "OFFER_EXPIRED", expired.reservationId()),
            List.of(secondUserId, "OFFERED", successionId));
  }

  @Test
  @DisplayName("같은 OfferExpired를 두 번 처리하면 배정·알림·이력은 한 번만 남는다")
  void processesSameOfferExpiredOnce() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    ExpiredSuccession expired = insertExpiredSuccession(insertUser(), slotId);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 20);
    Long third = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    reservationExpiryService.expire(expired.reservationId());
    UUID eventId = onlyOutboxEventId();

    processExpired(eventId, slotId, expired);
    processExpired(eventId, slotId, expired);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatuses(second, third)).containsExactly("OFFERED", "WAITING");
    assertThat(
            count("SELECT COUNT(*) FROM reservation WHERE type = 'SUCCESSION' AND status = 'HELD'"))
        .isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistories(eventId)).hasSize(4);
    assertThat(notifications()).hasSize(2);
  }

  @Test
  @DisplayName("만료 뒤 2순위가 같은 날 진행 중 예약이 있으면 SKIPPED_LIMIT로 넘기고 3순위가 OFFERED다")
  void skipsNextWithReservationOnSameDateAfterOfferExpired() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    ExpiredSuccession expired = insertExpiredSuccession(insertUser(), slotId);
    Long secondUserId = insertUser();
    insertConfirmed(secondUserId, insertSlot(DAY_AFTER_14, 6000, 0, 0));
    Long second = insertWaitlist(secondUserId, slotId, "WAITING", 20);
    Long thirdUserId = insertUser();
    Long third = insertWaitlist(thirdUserId, slotId, "WAITING", 10);
    reservationExpiryService.expire(expired.reservationId());
    UUID eventId = onlyOutboxEventId();

    processExpired(eventId, slotId, expired);

    assertThat(waitlistStatuses(expired.waitlistId(), second, third))
        .containsExactly("OFFER_EXPIRED", "SKIPPED_LIMIT", "OFFERED");
    Long successionId = heldSuccessionId(slotId);
    assertSuccessionHeld(successionId, thirdUserId, slotId, third);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistories(eventId))
        .contains(
            List.of("WAITLIST", second, "WAITING", "SKIPPED_LIMIT"),
            List.of("WAITLIST", third, "WAITING", "OFFERED"));
  }

  @Test
  @DisplayName("1순위가 승계 배정을 포기하면 그 OfferExpired로 2순위가 OFFERED이고 포기한 사람 알림·HANDED_OVER는 없다")
  void assignsNextAfterAbandonedSuccession() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long firstUserId = insertUser();
    ExpiredSuccession abandoned = insertExpiredSuccession(firstUserId, slotId);
    // 포기는 기한 전에만 할 수 있다 (#45)
    jdbcTemplate.update(
        "UPDATE reservation SET expires_at = NOW(6) + INTERVAL 5 MINUTE WHERE id = ?",
        abandoned.reservationId());
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId, "WAITING", 20);
    Long third = insertWaitlist(insertUser(), slotId, "WAITING", 10);

    reservationService.abandon(firstUserId, abandoned.reservationId());
    UUID eventId = onlyOutboxEventId();
    processExpired(eventId, slotId, abandoned);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(waitlistStatuses(abandoned.waitlistId(), second, third))
        .containsExactly("OFFER_EXPIRED", "OFFERED", "WAITING");
    Long successionId = heldSuccessionId(slotId);
    assertSuccessionHeld(successionId, secondUserId, slotId, second);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(eventHistories(eventId))
        .containsExactlyInAnyOrder(
            List.of("RESERVATION", abandoned.reservationId(), "HELD", "EXPIRED"),
            List.of("WAITLIST", abandoned.waitlistId(), "OFFERED", "OFFER_EXPIRED"),
            List.of("WAITLIST", second, "WAITING", "OFFERED"),
            List.of("RESERVATION", successionId, "", "HELD"));
    assertThat(notifications()).containsExactly(List.of(secondUserId, "OFFERED", successionId));
  }

  @Test
  @DisplayName("대기자가 없는 슬롯에서 승계 배정을 포기하면 그 OfferExpired로 자리를 일반 예약으로 열고 알림은 없다")
  void opensSlotWhenNoWaitingAfterAbandonedSuccession() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long firstUserId = insertUser();
    ExpiredSuccession abandoned = insertExpiredSuccession(firstUserId, slotId);
    jdbcTemplate.update(
        "UPDATE reservation SET expires_at = NOW(6) + INTERVAL 5 MINUTE WHERE id = ?",
        abandoned.reservationId());

    reservationService.abandon(firstUserId, abandoned.reservationId());
    assertThat(slotCounters(slotId)).containsExactly(0, 1);
    UUID eventId = onlyOutboxEventId();
    processExpired(eventId, slotId, abandoned);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(count("SELECT COUNT(*) FROM reservation WHERE status = 'HELD'")).isZero();
    assertThat(eventHistories(eventId))
        .containsExactly(
            List.of("RESERVATION", abandoned.reservationId(), "HELD", "EXPIRED"),
            List.of("WAITLIST", abandoned.waitlistId(), "OFFERED", "OFFER_EXPIRED"),
            slotOpened(slotId));
    assertThat(exhaustedReasons(eventId)).containsExactly("WAITLIST_EXHAUSTED");
    assertThat(notifications()).isEmpty();
  }

  @Test
  @DisplayName("만료 뒤 대기자가 없으면 자리를 일반 예약으로 열고 OFFER_EXPIRED 알림만 남는다")
  void opensSlotWhenNoWaitingAfterOfferExpired() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    Long firstUserId = insertUser();
    ExpiredSuccession expired = insertExpiredSuccession(firstUserId, slotId);
    reservationExpiryService.expire(expired.reservationId());
    UUID eventId = onlyOutboxEventId();

    processExpired(eventId, slotId, expired);

    assertThat(inboxCount(eventId)).isEqualTo(1);
    assertThat(slotCounters(slotId)).containsExactly(1, 0);
    assertThat(count("SELECT COUNT(*) FROM reservation WHERE status = 'HELD'")).isZero();
    // 만료 트랜잭션의 두 이력은 OfferExpired와 같은 eventId로 남는다
    assertThat(eventHistories(eventId))
        .containsExactly(
            List.of("RESERVATION", expired.reservationId(), "HELD", "EXPIRED"),
            List.of("WAITLIST", expired.waitlistId(), "OFFERED", "OFFER_EXPIRED"),
            slotOpened(slotId));
    assertThat(exhaustedReasons(eventId)).containsExactly("WAITLIST_EXHAUSTED");
    assertThat(notifications())
        .containsExactly(List.of(firstUserId, "OFFER_EXPIRED", expired.reservationId()));
  }

  @Test
  @DisplayName("2순위도 기한 안에 결제하지 않으면 다시 만료되어 3순위가 OFFERED다")
  void chainsToThirdWhenSecondAlsoExpires() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    ExpiredSuccession expired = insertExpiredSuccession(insertUser(), slotId);
    Long secondUserId = insertUser();
    Long second = insertWaitlist(secondUserId, slotId, "WAITING", 20);
    Long thirdUserId = insertUser();
    Long third = insertWaitlist(thirdUserId, slotId, "WAITING", 10);
    reservationExpiryService.expire(expired.reservationId());
    processExpired(onlyOutboxEventId(), slotId, expired);
    Long secondSuccessionId = heldSuccessionId(slotId);

    jdbcTemplate.update(
        "UPDATE reservation SET expires_at = NOW(6) - INTERVAL 1 SECOND WHERE id = ?",
        secondSuccessionId);
    reservationExpiryService.expire(secondSuccessionId);
    UUID secondEventId = latestOfferExpiredEventId();
    processExpired(secondEventId, slotId, new ExpiredSuccession(secondSuccessionId, second));

    assertThat(waitlistStatuses(expired.waitlistId(), second, third))
        .containsExactly("OFFER_EXPIRED", "OFFER_EXPIRED", "OFFERED");
    assertSuccessionHeld(heldSuccessionId(slotId), thirdUserId, slotId, third);
    assertThat(slotCounters(slotId)).containsExactly(0, 0);
    assertThat(notifications())
        .extracting(row -> row.get(1))
        .containsExactly("OFFER_EXPIRED", "OFFERED", "OFFER_EXPIRED", "OFFERED");
    assertThat(
            count(
                "SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 'OFFER_EXPIRED'",
                secondUserId))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("OfferExpired의 slotId·waitlistId가 만료된 예약과 다르거나 예약이 아직 HELD면 예외로 롤백해 inbox도 남지 않는다")
  void rejectsOfferExpiredMismatch() {
    Long slotId = insertSlot(DAY_AFTER_10, 6000, 0, 0);
    ExpiredSuccession expired = insertExpiredSuccession(insertUser(), slotId);
    Long second = insertWaitlist(insertUser(), slotId, "WAITING", 10);
    Long otherSlotId = insertSlot(DAY_AFTER_14, 6000, 1, 0);
    UUID early = UUID.randomUUID();

    // 아직 만료 처리 전(HELD)인 예약을 가리키는 이벤트
    assertThatThrownBy(() -> processExpired(early, slotId, expired))
        .isInstanceOf(IllegalStateException.class);
    assertThat(inboxCount(early)).isZero();

    reservationExpiryService.expire(expired.reservationId());
    UUID eventId = onlyOutboxEventId();
    assertThatThrownBy(() -> processExpired(eventId, otherSlotId, expired))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(
            () ->
                processExpired(
                    eventId, slotId, new ExpiredSuccession(expired.reservationId(), second)))
        .isInstanceOf(IllegalStateException.class);

    assertThat(inboxCount(eventId)).isZero();
    assertThat(waitlistStatuses(second)).containsExactly("WAITING");
    assertThat(slotCounters(slotId)).containsExactly(0, 1);

    // 정상 값으로 다시 처리해 ④(처리되지 않은 이벤트)도 남기지 않는다
    processExpired(eventId, slotId, expired);
    assertThat(waitlistStatuses(second)).containsExactly("OFFERED");
  }

  // --- 확인 ---

  private void assertSuccessionHeld(Long reservationId, Long userId, Long slotId, Long waitlistId) {
    Map<String, Object> reservation = row("reservation", reservationId);
    assertThat(((Number) reservation.get("user_id")).longValue()).isEqualTo(userId);
    assertThat(((Number) reservation.get("slot_id")).longValue()).isEqualTo(slotId);
    assertThat(((Number) reservation.get("waitlist_id")).longValue()).isEqualTo(waitlistId);
    assertThat(reservation.get("type")).isEqualTo("SUCCESSION");
    assertThat(reservation.get("status")).isEqualTo("HELD");
    // 기한은 같은 INSERT 문의 DB NOW(6)에서 정확히 10분 뒤다
    LocalDateTime createdAt = (LocalDateTime) reservation.get("created_at");
    LocalDateTime expiresAt = (LocalDateTime) reservation.get("expires_at");
    assertThat(Duration.between(createdAt, expiresAt)).isEqualTo(Duration.ofMinutes(10));
  }

  /** docs/erd.md 정합성 검사 쿼리 ①·②·③·④. */
  private void assertConsistencyQueriesReturnNoRows() {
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
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id
                HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')
                """))
        .as("③ 중복 승계")
        .isEmpty();
    assertThat(
            jdbcTemplate.queryForList(
                """
                SELECT o.event_id FROM outbox o LEFT JOIN inbox i ON i.event_id = o.event_id
                WHERE i.id IS NULL AND o.created_at < NOW(6) - INTERVAL 1 MINUTE
                """))
        .as("④ 처리되지 않은 이벤트")
        .isEmpty();
  }

  // --- 처리 ---

  private void process(UUID eventId, Long slotId, Long cancelledReservationId) {
    inboxService.process(
        new ReceivedEvent(
            eventId, slotId, new ReservationCancelledPayload(cancelledReservationId)));
  }

  private void processExpired(UUID eventId, Long slotId, ExpiredSuccession expired) {
    inboxService.process(
        new ReceivedEvent(
            eventId,
            slotId,
            new OfferExpiredPayload(expired.reservationId(), expired.waitlistId())));
  }

  /** 컨슈머 3개가 파티션을 1개씩 맡을 때까지 기다린다. 시작 직후의 리밸런스 시간이 5초 안에 들어가지 않게 한다. */
  private void awaitStableAssignment() {
    ConcurrentMessageListenerContainer<?, ?> container =
        (ConcurrentMessageListenerContainer<?, ?>)
            listenerRegistry.getListenerContainers().iterator().next();
    await()
        .atMost(Duration.ofSeconds(30))
        .until(
            () ->
                container.getContainers().stream()
                    .map(child -> child.getAssignedPartitions().size())
                    .toList()
                    .equals(List.of(1, 1, 1)));
  }

  // --- 조회 ---

  private UUID onlyOutboxEventId() {
    return UUID.fromString(
        jdbcTemplate.queryForObject("SELECT event_id FROM outbox", String.class));
  }

  private Long onlySuccessionId(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT id FROM reservation WHERE slot_id = ? AND type = 'SUCCESSION'", Long.class, slotId);
  }

  private Long heldSuccessionId(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT id FROM reservation WHERE slot_id = ? AND type = 'SUCCESSION' AND status = 'HELD'",
        Long.class,
        slotId);
  }

  private UUID latestOfferExpiredEventId() {
    return UUID.fromString(
        jdbcTemplate.queryForObject(
            "SELECT event_id FROM outbox WHERE event_type = 'OfferExpired' ORDER BY id DESC LIMIT 1",
            String.class));
  }

  private List<String> waitlistStatuses(Long... ids) {
    return Arrays.stream(ids)
        .map(
            id ->
                jdbcTemplate.queryForObject(
                    "SELECT status FROM waitlist WHERE id = ?", String.class, id))
        .toList();
  }

  /** 배정이 남긴 이력 [target_type, target_id, from_status(생성이면 ""), to_status]. 같은 eventId인 취소 자신의 이력은 뺀다. */
  private List<List<Object>> eventHistories(UUID eventId) {
    return jdbcTemplate.query(
        "SELECT target_type, target_id, from_status, to_status FROM status_history "
            + "WHERE event_id = ? AND to_status <> 'CANCELLED' ORDER BY id",
        (rs, rowNum) ->
            List.of(
                rs.getString(1),
                rs.getLong(2),
                rs.getString(3) == null ? "" : rs.getString(3),
                rs.getString(4)),
        eventId.toString());
  }

  /** 대기자 없음으로 자리를 연 슬롯 이력. 슬롯 상태는 바뀌지 않는다. */
  private List<Object> slotOpened(Long slotId) {
    return List.of("SLOT", slotId, "ACTIVE", "ACTIVE");
  }

  private List<String> exhaustedReasons(UUID eventId) {
    return jdbcTemplate.queryForList(
        "SELECT reason FROM status_history WHERE event_id = ? AND target_type = 'SLOT'",
        String.class,
        eventId.toString());
  }

  /** docs/erd.md ⑥ 승계 멈춤. */
  private List<Map<String, Object>> stalePendingSlots() {
    return jdbcTemplate.queryForList(
        "SELECT s.id FROM slot s WHERE s.pending_assignment > 0 "
            + "AND s.updated_at < NOW(6) - INTERVAL 1 MINUTE");
  }

  /** [user_id, type, reservation_id] */
  private List<List<Object>> notifications() {
    return jdbcTemplate.query(
        "SELECT user_id, type, reservation_id FROM notification ORDER BY id",
        (rs, rowNum) -> List.of(rs.getLong(1), rs.getString(2), rs.getLong(3)));
  }

  private String notificationBody(String type) {
    return jdbcTemplate.queryForObject(
        "SELECT body FROM notification WHERE type = ?", String.class, type);
  }

  /** [remaining, pending_assignment] */
  private List<Integer> slotCounters(Long slotId) {
    return jdbcTemplate.queryForObject(
        "SELECT remaining, pending_assignment FROM slot WHERE id = ?",
        (rs, rowNum) -> List.of(rs.getInt(1), rs.getInt(2)),
        slotId);
  }

  private int inboxCount(UUID eventId) {
    return count("SELECT COUNT(*) FROM inbox WHERE event_id = ?", eventId.toString());
  }

  private Map<String, Object> row(String table, Long id) {
    return jdbcTemplate.queryForMap("SELECT * FROM " + table + " WHERE id = ?", id);
  }

  private int count(String sql, Object... args) {
    return jdbcTemplate.queryForObject(sql, Integer.class, args);
  }

  // --- 준비 ---

  private void deleteAll() {
    for (String table :
        List.of(
            "inbox",
            "outbox",
            "notification",
            "status_history",
            "payment",
            "reservation",
            "waitlist",
            "slot",
            "space",
            "facility",
            "users")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
  }

  private Long insertUser() {
    String email = "succession-" + ++sequence + "@example.com";
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '김민수', NOW(6))",
        email);
    return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
  }

  /** 정원 1. startAt은 DB 시각 기준 SQL 식이다. */
  private Long insertSlot(String startAt, int price, int remaining, int pendingAssignment) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, pending_assignment) "
            + "VALUES (?, %1$s, %1$s + INTERVAL 2 HOUR, ?, ?, ?, ?)".formatted(startAt),
        spaceId,
        price,
        Math.max(1, remaining),
        remaining,
        pendingAssignment);
    return lastId("slot");
  }

  private Long insertConfirmed(Long ownerId, Long slotId) {
    return insertReservation(ownerId, slotId, "CONFIRMED");
  }

  private Long insertReservation(Long ownerId, Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, expires_at, status) "
            + "VALUES (?, ?, ?, 'NORMAL', NOW(6) + INTERVAL 10 MINUTE, ?)",
        "FP-SUCC-%04d".formatted(++sequence),
        ownerId,
        slotId,
        status);
    return lastId("reservation");
  }

  private Long insertConfirmedWithPayment(Long ownerId, Long slotId) {
    Long reservationId = insertConfirmed(ownerId, slotId);
    jdbcTemplate.update(
        "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) "
            + "VALUES (?, ?, 'APPROVE', 6000, 'APPROVED')",
        reservationId,
        "succession-test-" + ++sequence);
    return reservationId;
  }

  /** secondsAgo초 전에 등록한 대기. 클수록 앞 순번이다. */
  private Long insertWaitlist(Long userId, Long slotId, String status, int secondsAgo) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, created_at) "
            + "VALUES (?, ?, ?, NOW(6) - INTERVAL ? SECOND)",
        userId,
        slotId,
        status,
        secondsAgo);
    return lastId("waitlist");
  }

  private record ExpiredSuccession(Long reservationId, Long waitlistId) {}

  /**
   * 이미 배정받았지만 결제 기한이 지난 승계 HELD. 대기는 가장 앞 순번(60초 전 등록)의 OFFERED다. 아직 만료 처리 전이라 슬롯의 승계 대기 자리는
   * 그대로다.
   */
  private ExpiredSuccession insertExpiredSuccession(Long userId, Long slotId) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status, offered_at, created_at) "
            + "VALUES (?, ?, 'OFFERED', NOW(6) - INTERVAL 11 MINUTE, NOW(6) - INTERVAL 60 SECOND)",
        userId,
        slotId);
    Long waitlistId = lastId("waitlist");
    jdbcTemplate.update(
        "INSERT INTO reservation (reservation_no, user_id, slot_id, type, waitlist_id, expires_at, status) "
            + "VALUES (?, ?, ?, 'SUCCESSION', ?, NOW(6) - INTERVAL 1 SECOND, 'HELD')",
        "FP-SUCC-%04d".formatted(++sequence),
        userId,
        slotId,
        waitlistId);
    return new ExpiredSuccession(lastId("reservation"), waitlistId);
  }

  /** 호출한 스레드의 트랜잭션과 다른 커넥션에서 커밋한다. */
  private void insertWaitlistInOtherTransaction(Long userId, Long slotId, int secondsAgo) {
    try {
      CompletableFuture.runAsync(() -> insertWaitlist(userId, slotId, "WAITING", secondsAgo))
          .get(10, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new IllegalStateException("waitlist insert in other transaction failed", e);
    }
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }
}
