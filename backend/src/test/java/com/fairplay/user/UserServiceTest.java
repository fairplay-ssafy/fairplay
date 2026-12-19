package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.domain.User;
import com.fairplay.user.dto.SignupRequest;
import java.sql.SQLException;
import java.time.Clock;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

  private static final SignupRequest SIGNUP =
      new SignupRequest("signup@example.com", "Signup123!", "Signup123!", "김민수", true, true);

  @Mock UserRepository userRepository;
  @Mock PasswordEncoder passwordEncoder;
  private UserService userService;

  @BeforeEach
  void setUp() {
    userService = new UserService(userRepository, passwordEncoder, Clock.system(ClockConfig.SEOUL));
  }

  @Test
  @DisplayName("이메일이 이미 등록되어 있으면 비밀번호를 해시하거나 저장하기 전에 중복 오류를 준다")
  void checksDuplicateBeforeSaving() {
    given(userRepository.existsByEmail(SIGNUP.email())).willReturn(true);

    assertThatThrownBy(() -> userService.signup(SIGNUP))
        .isInstanceOfSatisfying(
            BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.EMAIL_DUPLICATE));
    verifyNoInteractions(passwordEncoder);
    verify(userRepository, never()).saveAndFlush(any(User.class));
  }

  @ParameterizedTest
  @ValueSource(strings = {"uk_users_email", "users.uk_users_email"})
  @DisplayName("저장할 때 이메일 UNIQUE 제약을 위반하면 중복 오류를 준다")
  void translatesEmailUniqueConstraintViolation(String constraintName) {
    given(passwordEncoder.encode(SIGNUP.password())).willReturn("bcrypt-hash");
    given(userRepository.saveAndFlush(any(User.class)))
        .willThrow(constraintViolation(constraintName));

    assertThatThrownBy(() -> userService.signup(SIGNUP))
        .isInstanceOfSatisfying(
            BusinessException.class,
            error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.EMAIL_DUPLICATE));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"PRIMARY", "ck_users_status"})
  @DisplayName("다른 DB 제약을 위반하면 원래 예외를 전달한다")
  void preservesOtherIntegrityFailures(String constraintName) {
    DataIntegrityViolationException failure = constraintViolation(constraintName);
    given(passwordEncoder.encode(SIGNUP.password())).willReturn("bcrypt-hash");
    given(userRepository.saveAndFlush(any(User.class))).willThrow(failure);

    assertThatThrownBy(() -> userService.signup(SIGNUP)).isSameAs(failure);
  }

  private static DataIntegrityViolationException constraintViolation(String constraintName) {
    return new DataIntegrityViolationException(
        "DB constraint violation",
        new ConstraintViolationException(
            "constraint violation", new SQLException("constraint violation"), constraintName));
  }
}
