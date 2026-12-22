package com.fairplay.payment;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** JDBC INSERT는 ADR 44처럼 Hibernate의 rollback-only 표시를 피한다. 잠금 조회로 최신 결과를 읽는다. */
@Repository
@RequiredArgsConstructor
public class PaymentStore {
  private final JdbcTemplate jdbc;

  public record Identity(Long userId, Long slotId) {}

  public record Attempt(Long id, Long reservationId, String status, String scenario) {}

  public Identity identity(Long reservationId) {
    List<Identity> rows =
        jdbc.query(
            "SELECT user_id, slot_id FROM reservation WHERE id = ?",
            (rs, n) -> new Identity(rs.getLong(1), rs.getLong(2)),
            reservationId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public Attempt find(String key) {
    List<Attempt> rows =
        jdbc.query(
            "SELECT id, reservation_id, status, scenario FROM payment WHERE idempotency_key = ? FOR UPDATE",
            (rs, n) -> new Attempt(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)),
            key);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  public boolean insert(Long reservationId, String key, String scenario, int amount) {
    try {
      jdbc.update(
          "INSERT INTO payment (reservation_id, idempotency_key, scenario, amount, status) VALUES (?, ?, ?, ?, 'REQUESTED')",
          reservationId,
          key,
          scenario,
          amount);
      return true;
    } catch (DuplicateKeyException e) {
      if (!e.getMessage().contains("uk_payment_idempotency")) throw e;
      return false;
    }
  }
}
