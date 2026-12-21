package com.fairplay.user;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.domain.User;
import com.fairplay.user.dto.SignupRequest;
import com.fairplay.user.dto.SignupResponse;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserService {

  private static final String EMAIL_UNIQUE_CONSTRAINT = "uk_users_email";

  private final UserRepository userRepository;
  private final PasswordEncoder passwordEncoder;
  private final Clock clock;

  private static final String DUMMY_HASH =
      new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
          .encode("unused-password");

  @Transactional(readOnly = true)
  public com.fairplay.user.dto.LoginResponse login(com.fairplay.user.dto.LoginRequest request) {
    var user = userRepository.findByEmail(request.email() == null ? "" : request.email());
    String password = request.password() == null ? "" : request.password();
    boolean tooLong = password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72;
    boolean matches =
        passwordEncoder.matches(
            tooLong ? "" : password, user.map(User::getPasswordHash).orElse(DUMMY_HASH));
    if (tooLong
        || !matches
        || user.isEmpty()
        || user.get().getStatus() != com.fairplay.user.domain.UserStatus.ACTIVE) {
      throw new BusinessException(ErrorCode.LOGIN_FAILED);
    }
    return new com.fairplay.user.dto.LoginResponse(user.get().getId(), user.get().getName());
  }

  @Transactional
  public SignupResponse signup(SignupRequest request) {
    if (userRepository.existsByEmail(request.email())) {
      throw new BusinessException(ErrorCode.EMAIL_DUPLICATE);
    }

    User user =
        User.builder()
            .email(request.email())
            .passwordHash(passwordEncoder.encode(request.password()))
            .name(request.name())
            .termsAgreedAt(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS))
            .notifyOptIn(request.notifyOptIn())
            .build();

    try {
      // 사전 조회 이후의 동시 가입은 DB UNIQUE 제약이 막는다.
      User savedUser = userRepository.saveAndFlush(user);
      return new SignupResponse(savedUser.getId(), savedUser.getEmail(), savedUser.getName());
    } catch (DataIntegrityViolationException e) {
      if (isEmailDuplicate(e)) {
        throw new BusinessException(ErrorCode.EMAIL_DUPLICATE);
      }
      throw e;
    }
  }

  private static boolean isEmailDuplicate(DataIntegrityViolationException exception) {
    for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
      if (cause instanceof ConstraintViolationException violation) {
        String constraint = violation.getConstraintName();
        return EMAIL_UNIQUE_CONSTRAINT.equals(constraint)
            || (constraint != null && constraint.endsWith("." + EMAIL_UNIQUE_CONSTRAINT));
      }
    }
    return false;
  }
}
