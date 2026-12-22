package com.fairplay.user.domain;

import com.fairplay.global.common.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Getter
@Entity
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseEntity {

  @Column(name = "email", nullable = false, length = 255)
  private String email;

  @Column(name = "password_hash", nullable = false, length = 100)
  private String passwordHash;

  @Column(name = "name", nullable = false, length = 50)
  private String name;

  @Column(name = "is_demo", nullable = false)
  private boolean isDemo;

  // DATETIME(6)에 서울 현지 시각을 JDBC의 LocalDateTime으로 직접 저장한다.
  @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
  @Column(name = "terms_agreed_at", nullable = false)
  private LocalDateTime termsAgreedAt;

  @Column(name = "notify_opt_in", nullable = false)
  private boolean notifyOptIn;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 20)
  private UserStatus status;

  @Builder
  private User(
      String email,
      String passwordHash,
      String name,
      LocalDateTime termsAgreedAt,
      boolean notifyOptIn) {
    this.email = email;
    this.passwordHash = passwordHash;
    this.name = name;
    this.isDemo = false;
    this.termsAgreedAt = termsAgreedAt;
    this.notifyOptIn = notifyOptIn;
    this.status = UserStatus.ACTIVE;
  }

  /** 시연 계정(demo profile). 가입 화면으로 만든 계정과 is_demo로 구분한다. */
  public static User demo(
      String email, String passwordHash, String name, LocalDateTime termsAgreedAt) {
    User user =
        User.builder()
            .email(email)
            .passwordHash(passwordHash)
            .name(name)
            .termsAgreedAt(termsAgreedAt)
            .notifyOptIn(true)
            .build();
    user.isDemo = true;
    return user;
  }
}
