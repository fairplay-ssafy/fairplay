package com.fairplay.payment;

import com.fairplay.payment.domain.Payment;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {
  @Modifying(clearAutomatically = true)
  @Query(
      value =
          "UPDATE payment SET status = :status, responded_at = NOW(6) WHERE id = :id AND status = 'REQUESTED' "
              + "AND (:status = 'APPROVED' OR EXISTS (SELECT 1 FROM reservation r WHERE r.id = reservation_id AND r.status = 'HELD' AND r.expires_at > NOW(6)))",
      nativeQuery = true)
  int completeIfRequested(@Param("id") Long id, @Param("status") String status);
}
