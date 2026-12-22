package com.fairplay.payment;

import com.fairplay.payment.domain.Payment;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {
  @Query(
      value = "SELECT id FROM payment WHERE reservation_id=:id AND pending_flag=1 FOR UPDATE",
      nativeQuery = true)
  java.util.List<Long> findPendingIds(@Param("id") Long reservationId);

  @Query(
      value =
          "SELECT id FROM payment WHERE status='PENDING' AND pg_respond_at <= NOW(6) ORDER BY pg_respond_at, id LIMIT 100",
      nativeQuery = true)
  java.util.List<Long> findDueIds();

  @Query(
      value =
          "SELECT COUNT(*) FROM payment WHERE id=:id AND status='PENDING' AND pg_respond_at <= NOW(6) FOR UPDATE",
      nativeQuery = true)
  int countDue(@Param("id") Long id);

  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE payment SET status='PENDING', pg_respond_at=TIMESTAMPADD(SECOND,:seconds,NOW(6)) WHERE id=:id AND status='REQUESTED' AND EXISTS (SELECT 1 FROM reservation r WHERE r.id=reservation_id AND r.status='HELD' AND r.expires_at>NOW(6))",
      nativeQuery = true)
  int pendIfRequested(@Param("id") Long id, @Param("seconds") int seconds);

  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE payment SET status=:status, responded_at=NOW(6), refunded_at=IF(:status='REFUNDED',NOW(6),NULL), refund_reason=IF(:status='REFUNDED','LATE_APPROVAL',NULL) WHERE id=:id AND status='PENDING' AND pg_respond_at<=NOW(6)",
      nativeQuery = true)
  int completeIfPending(@Param("id") Long id, @Param("status") String status);

  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE payment SET status = :status, responded_at = NOW(6) WHERE id = :id AND status = 'REQUESTED' "
              + "AND (:status = 'APPROVED' OR EXISTS (SELECT 1 FROM reservation r WHERE r.id = reservation_id AND r.status = 'HELD' AND r.expires_at > NOW(6)))",
      nativeQuery = true)
  int completeIfRequested(@Param("id") Long id, @Param("status") String status);
}
