package com.fairplay.user;

import com.fairplay.user.domain.User;
import com.fairplay.user.domain.UserStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

  Optional<User> findByEmail(String email);

  boolean existsByEmail(String email);

  /**
   * 사용자 행을 SELECT … FOR UPDATE로 잠근다. 1인 한도·대기 3건 검사 전에 부른다.
   *
   * <p>트랜잭션의 첫 쿼리여야 한다. 일반 SELECT가 먼저 나가면 REPEATABLE READ 스냅샷이 잠금 전에 고정되어, 잠금을 기다리는 동안
   * 커밋된 예약을 보지 못한다.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT u FROM User u WHERE u.id = :userId")
  Optional<User> findByIdForUpdate(@Param("userId") Long userId);

  /** 알림 수신 동의 한 컬럼만 바꾼다. 다른 컬럼(email, name, is_demo, status 등)은 건드리지 않는다. 바뀐 행 수를 돌려준다. */
  @Modifying(clearAutomatically = true)
  @Query("UPDATE User u SET u.notifyOptIn = :notifyOptIn WHERE u.id = :userId")
  int updateNotifyOptIn(@Param("userId") Long userId, @Param("notifyOptIn") boolean notifyOptIn);

  /** 시연 계정(is_demo) 중 status가 일치하는 계정을 id 오름차순으로. demo profile의 계정 목록에 쓴다. */
  @Query("SELECT u FROM User u WHERE u.isDemo = true AND u.status = :status ORDER BY u.id")
  List<User> findDemoUsers(@Param("status") UserStatus status);

  /** id가 시연 계정(is_demo)이고 status가 일치할 때만 돌려준다. 일반 계정은 비어 있다. */
  @Query("SELECT u FROM User u WHERE u.id = :userId AND u.isDemo = true AND u.status = :status")
  Optional<User> findDemoUser(@Param("userId") Long userId, @Param("status") UserStatus status);
}
