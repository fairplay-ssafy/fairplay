package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.*;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationExpiryIntegrationTest {
  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
  com.fairplay.global.history.StatusHistoryRecorder history;

  @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
  com.fairplay.notification.NotificationRecorder notifications;

  @Autowired ReservationExpiryService expiry;
  @Autowired ReservationExpiryScheduler scheduler;
  @Autowired ReservationService reservations;
  @Autowired JdbcTemplate jdbc;
  @Autowired TransactionTemplate tx;
  Long user, slot, reservation;

  @BeforeEach
  void setup() {
    clean();
    jdbc.update(
        "INSERT INTO users(email,password_hash,name,terms_agreed_at) VALUES ('expiry@example.com','hash','만료',NOW(6))");
    user = jdbc.queryForObject("SELECT id FROM users", Long.class);
    jdbc.update(
        "INSERT INTO facility(source_key,name,area_name,lat,lng,pay_type,source_updated_at) VALUES ('expiry','시설','중구',37.5,127,'PAID','2026-12-01')");
    jdbc.update(
        "INSERT INTO space(facility_id,name,space_no,sport,weekday_svc_id) SELECT id,'코트',1,'테니스','expiry' FROM facility");
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT id,TIMESTAMP(CURDATE())+INTERVAL 1 DAY+INTERVAL 10 HOUR,TIMESTAMP(CURDATE())+INTERVAL 1 DAY+INTERVAL 12 HOUR,6000,1,0 FROM space");
    slot = jdbc.queryForObject("SELECT id FROM slot", Long.class);
    jdbc.update(
        "INSERT INTO reservation(reservation_no,user_id,slot_id,type,expires_at,status) VALUES ('FP-1205-0049',?,?,'NORMAL',NOW(6)-INTERVAL 1 SECOND,'HELD')",
        user,
        slot);
    reservation = jdbc.queryForObject("SELECT id FROM reservation", Long.class);
  }

  @AfterEach
  void cleanup() {
    try {
      assertThat(
              jdbc.queryForList(
                  "SELECT s.id, s.capacity, s.remaining, s.pending_assignment, COUNT(r.id) AS active FROM slot s LEFT JOIN reservation r ON r.slot_id = s.id AND r.status IN ('HELD','CONFIRMED') GROUP BY s.id HAVING s.capacity <> s.remaining + s.pending_assignment + COUNT(r.id)"))
          .isEmpty();
    } finally {
      clean();
    }
  }

  void clean() {
    for (String table :
        new String[] {
          "status_history",
          "inbox",
          "outbox",
          "notification",
          "payment",
          "reservation",
          "waitlist",
          "favorite",
          "slot",
          "space",
          "facility",
          "users"
        }) jdbc.update("DELETE FROM " + table);
  }

  @Test
  @DisplayName("스케줄러 만료와 중복 실행은 자리와 TIMEOUT 이력을 정확히 한 번 반환한다")
  void expiresOnce() {
    scheduler.expireDue();
    scheduler.expireDue();
    assertThat(jdbc.queryForMap("SELECT status,close_reason,closed_at FROM reservation"))
        .containsEntry("status", "EXPIRED")
        .containsEntry("close_reason", "TIMEOUT")
        .doesNotContainEntry("closed_at", null);
    assertThat(jdbc.queryForObject("SELECT remaining FROM slot", Integer.class)).isEqualTo(1);
    assertThat(jdbc.queryForList("SELECT from_status,to_status,reason FROM status_history"))
        .singleElement()
        .satisfies(
            row ->
                assertThat(row)
                    .containsEntry("from_status", "HELD")
                    .containsEntry("to_status", "EXPIRED")
                    .containsEntry("reason", "TIMEOUT"));
    assertThatThrownBy(() -> expiry.expire(reservation)).isInstanceOf(BusinessException.class);
  }

  @Test
  @DisplayName("기한 전 일반 예약과 기한 전 승계 예약은 만료 대상에서 제외하고, 기한 지난 승계 예약은 대상이다")
  void excludesOtherHolds() {
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)+INTERVAL 1 HOUR");
    assertThat(expiry.findDueIds()).isEmpty();
    toSuccession();
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)+INTERVAL 1 HOUR");
    scheduler.expireDue();
    assertThat(expiry.findDueIds()).isEmpty();
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox", Integer.class)).isZero();
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)-INTERVAL 1 SECOND");
    assertThat(expiry.findDueIds()).containsExactly(reservation);
  }

  @Test
  @DisplayName("기한 지난 승계 예약은 EXPIRED·OFFER_EXPIRED·승계 대기 자리 +1·OfferExpired·이력 2행·알림을 정확히 한 번 남긴다")
  void expiresSuccessionOnce() {
    Long waitlist = toSuccession();

    scheduler.expireDue();
    scheduler.expireDue();

    assertThat(jdbc.queryForMap("SELECT status,close_reason,closed_at FROM reservation"))
        .containsEntry("status", "EXPIRED")
        .containsEntry("close_reason", "TIMEOUT")
        .doesNotContainEntry("closed_at", null);
    assertThat(jdbc.queryForMap("SELECT status,closed_at,active_flag FROM waitlist"))
        .containsEntry("status", "OFFER_EXPIRED")
        .containsEntry("active_flag", null)
        .doesNotContainEntry("closed_at", null);
    // 자리는 일반 개방하지 않고 다음 순번 배정을 기다린다
    assertThat(jdbc.queryForMap("SELECT remaining,pending_assignment FROM slot"))
        .containsEntry("remaining", 0)
        .containsEntry("pending_assignment", 1);

    var event = jdbc.queryForMap("SELECT event_id,event_type,slot_id,payload,status FROM outbox");
    assertThat(event)
        .containsEntry("event_type", "OfferExpired")
        .containsEntry("status", "PENDING");
    assertThat(((Number) event.get("slot_id")).longValue()).isEqualTo(slot);
    assertThat(
            jdbc.queryForObject(
                "SELECT JSON_EXTRACT(payload,'$.reservationId') = ? AND JSON_EXTRACT(payload,'$.waitlistId') = ? FROM outbox",
                Boolean.class,
                reservation,
                waitlist))
        .isTrue();
    String eventId = (String) event.get("event_id");

    assertThat(
            jdbc.query(
                "SELECT target_type,target_id,from_status,to_status,reason,event_id FROM status_history ORDER BY id",
                (rs, n) ->
                    java.util.List.of(
                        rs.getString(1),
                        rs.getLong(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6))))
        .containsExactly(
            java.util.List.of("RESERVATION", reservation, "HELD", "EXPIRED", "TIMEOUT", eventId),
            java.util.List.of(
                "WAITLIST", waitlist, "OFFERED", "OFFER_EXPIRED", "TIMEOUT", eventId));

    assertThat(jdbc.queryForMap("SELECT user_id,type,reservation_id,title FROM notification"))
        .containsEntry("type", "OFFER_EXPIRED")
        .containsEntry("title", "결제 기한이 지나 자리가 다음 순서로 넘어가요")
        .satisfies(
            row -> {
              assertThat(((Number) row.get("user_id")).longValue()).isEqualTo(user);
              assertThat(((Number) row.get("reservation_id")).longValue()).isEqualTo(reservation);
            });
    assertNoDuplicateSuccession();
    assertThatThrownBy(() -> expiry.expire(reservation))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_STATE));
  }

  @Test
  @DisplayName("무료 슬롯의 승계 예약이 만료되면 수락 기한 만료로 안내한다")
  void expiresFreeSuccessionWithAcceptanceTitle() {
    jdbc.update("UPDATE slot SET price=0");
    toSuccession();

    expiry.expire(reservation);

    assertThat(jdbc.queryForObject("SELECT title FROM notification", String.class))
        .isEqualTo("수락 기한이 지나 자리가 다음 순서로 넘어가요");
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment", Integer.class)).isZero();
  }

  @Test
  @DisplayName("이미 확정된 승계 예약은 만료하지 않고 아무것도 바꾸지 않는다")
  void skipsConfirmedSuccession() {
    Long waitlist = toSuccession();
    jdbc.update("UPDATE reservation SET status='CONFIRMED',confirmed_at=NOW(6)");
    jdbc.update("UPDATE waitlist SET status='ASSIGNED',closed_at=NOW(6) WHERE id=?", waitlist);

    assertThat(expiry.findDueIds()).isEmpty();
    assertThatThrownBy(() -> expiry.expire(reservation))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_STATE));
    assertThat(jdbc.queryForObject("SELECT pending_assignment FROM slot", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification", Integer.class)).isZero();
  }

  @Test
  @DisplayName("승계 예약의 대기가 OFFERED가 아니면 만료 전체를 롤백한다")
  void rollsBackWhenWaitlistNotOffered() {
    Long waitlist = toSuccession();
    jdbc.update("UPDATE waitlist SET status='WAITING',offered_at=NULL WHERE id=?", waitlist);

    assertThatThrownBy(() -> expiry.expire(reservation))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR));

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(jdbc.queryForObject("SELECT pending_assignment FROM slot", Integer.class)).isZero();
    assertSuccessionSideEffectsAbsent();
  }

  @Test
  @DisplayName("알림 저장이 실패하면 승계 만료의 상태·자리·이벤트·이력이 모두 롤백된다")
  void notificationFailureRollsBackSuccession() {
    Long waitlist = toSuccession();
    org.mockito.Mockito.doThrow(new IllegalStateException("notification unavailable"))
        .when(
            org.springframework.test.util.AopTestUtils
                .<com.fairplay.notification.NotificationRecorder>getUltimateTargetObject(
                    notifications))
        .recordOfferExpired(reservation);

    assertThatThrownBy(() -> expiry.expire(reservation)).isInstanceOf(IllegalStateException.class);

    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(
            jdbc.queryForObject("SELECT status FROM waitlist WHERE id=?", String.class, waitlist))
        .isEqualTo("OFFERED");
    assertThat(jdbc.queryForObject("SELECT pending_assignment FROM slot", Integer.class)).isZero();
    assertSuccessionSideEffectsAbsent();
  }

  @Test
  @DisplayName("외부 트랜잭션 롤백이면 승계 만료의 상태·자리·이벤트·이력·알림이 함께 복구된다")
  void rollsBackSuccessionAtomically() {
    Long waitlist = toSuccession();
    tx.executeWithoutResult(
        s -> {
          expiry.expire(reservation);
          s.setRollbackOnly();
        });
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(
            jdbc.queryForObject("SELECT status FROM waitlist WHERE id=?", String.class, waitlist))
        .isEqualTo("OFFERED");
    assertThat(jdbc.queryForObject("SELECT pending_assignment FROM slot", Integer.class)).isZero();
    assertSuccessionSideEffectsAbsent();
  }

  /** 준비한 일반 HELD를 같은 사용자의 OFFERED 대기에 연결된 승계 HELD로 바꾸고 대기 id를 돌려준다. 기한은 이미 지났다. */
  Long toSuccession() {
    jdbc.update(
        "INSERT INTO waitlist(user_id,slot_id,status,offered_at) VALUES (?,?,'OFFERED',NOW(6))",
        user,
        slot);
    Long waitlist = jdbc.queryForObject("SELECT id FROM waitlist", Long.class);
    jdbc.update(
        "UPDATE reservation SET type='SUCCESSION',waitlist_id=? WHERE id=?", waitlist, reservation);
    return waitlist;
  }

  void assertSuccessionSideEffectsAbsent() {
    for (String table : new String[] {"outbox", "status_history", "notification"}) {
      assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class))
          .as(table)
          .isZero();
    }
  }

  /** docs/erd.md 정합성 검사 쿼리 ③. */
  void assertNoDuplicateSuccession() {
    assertThat(
            jdbc.queryForList(
                "SELECT w.slot_id FROM waitlist w WHERE w.status = 'OFFERED' GROUP BY w.slot_id HAVING COUNT(*) <> (SELECT COUNT(*) FROM reservation r WHERE r.slot_id = w.slot_id AND r.type = 'SUCCESSION' AND r.status = 'HELD')"))
        .isEmpty();
  }

  @Test
  @DisplayName("DB 기한 정각부터 만료 대상이다")
  void boundary() {
    tx.executeWithoutResult(
        s -> {
          jdbc.execute("SET timestamp=1800000000");
          try {
            jdbc.update("UPDATE reservation SET expires_at=NOW(6)");
            assertThat(expiry.findDueIds()).containsExactly(reservation);
            expiry.expire(reservation);
          } finally {
            jdbc.execute("SET timestamp=0");
          }
        });
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("EXPIRED");
  }

  @Test
  @DisplayName("만료 뒤 같은 날 다른 슬롯을 예약할 수 있다")
  void releasesDailyLimit() {
    expiry.expire(reservation);
    jdbc.update(
        "INSERT INTO slot(space_id,start_at,end_at,price,capacity,remaining) SELECT space_id,start_at+INTERVAL 3 HOUR,end_at+INTERVAL 3 HOUR,6000,1,1 FROM slot WHERE id=?",
        slot);
    Long otherSlot = jdbc.queryForObject("SELECT MAX(id) FROM slot", Long.class);
    reservations.hold(user, otherSlot);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE status='HELD'", Integer.class))
        .isEqualTo(1);
  }

  @Test
  @DisplayName("이력 저장이 실패하면 만료 상태와 자리 반환도 롤백된다")
  void historyFailureRollsBack() {
    org.mockito.Mockito.doThrow(new IllegalStateException("history unavailable"))
        .when(
            org.springframework.test.util.AopTestUtils
                .<com.fairplay.global.history.StatusHistoryRecorder>getUltimateTargetObject(
                    history))
        .record(
            com.fairplay.global.history.domain.HistoryTargetType.RESERVATION,
            reservation,
            com.fairplay.reservation.domain.ReservationStatus.HELD,
            com.fairplay.reservation.domain.ReservationStatus.EXPIRED,
            "TIMEOUT");
    assertThatThrownBy(() -> expiry.expire(reservation)).isInstanceOf(IllegalStateException.class);
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(jdbc.queryForObject("SELECT remaining FROM slot", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM status_history", Integer.class)).isZero();
  }

  @Test
  @DisplayName("외부 트랜잭션 롤백이면 상태와 자리와 이력이 함께 복구된다")
  void rollsBackAtomically() {
    tx.executeWithoutResult(
        s -> {
          expiry.expire(reservation);
          s.setRollbackOnly();
        });
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
    assertThat(jdbc.queryForObject("SELECT remaining FROM slot", Integer.class)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM status_history", Integer.class)).isZero();
  }
}
