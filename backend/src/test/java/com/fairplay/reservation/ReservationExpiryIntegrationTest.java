package com.fairplay.reservation;

import static org.assertj.core.api.Assertions.*;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.error.BusinessException;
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
  @DisplayName("기한 전 일반 예약과 기한 지난 승계 예약은 만료 대상에서 제외한다")
  void excludesOtherHolds() {
    jdbc.update("UPDATE reservation SET expires_at=NOW(6)+INTERVAL 1 HOUR");
    assertThat(expiry.findDueIds()).isEmpty();
    jdbc.update("INSERT INTO waitlist(user_id,slot_id,status) VALUES (?,?,'OFFERED')", user, slot);
    jdbc.update(
        "UPDATE reservation SET type='SUCCESSION',waitlist_id=(SELECT id FROM waitlist),expires_at=NOW(6)-INTERVAL 1 SECOND");
    scheduler.expireDue();
    assertThat(expiry.findDueIds()).isEmpty();
    assertThat(jdbc.queryForObject("SELECT status FROM reservation", String.class))
        .isEqualTo("HELD");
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
