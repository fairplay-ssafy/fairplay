package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

import com.fairplay.global.error.*;
import com.fairplay.user.domain.User;
import com.fairplay.user.dto.LoginRequest;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

@ExtendWith(MockitoExtension.class)
class LoginServiceTest {
  @Mock UserRepository users;
  @Mock PasswordEncoder passwords;

  @Test
  @org.junit.jupiter.api.DisplayName("없는 이메일도 비밀번호를 검증한 뒤 로그인 실패를 반환한다")
  void missingEmailStillVerifiesPassword() {
    given(users.findByEmail("missing")).willReturn(Optional.empty());
    var service = new UserService(users, passwords, Clock.systemUTC());
    assertThatThrownBy(() -> service.login(new LoginRequest("missing", "wrong")))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e ->
                org.assertj.core.api.Assertions.assertThat(e.getErrorCode())
                    .isEqualTo(ErrorCode.LOGIN_FAILED));
    verify(passwords).matches(anyString(), anyString());
  }

  @Test
  @org.junit.jupiter.api.DisplayName("비밀번호가 틀리면 같은 로그인 실패를 반환한다")
  void wrongPasswordHasSameFailure() {
    var user = User.builder().email("known").passwordHash("hash").name("name").build();
    given(users.findByEmail("known")).willReturn(Optional.of(user));
    var service = new UserService(users, passwords, Clock.systemUTC());
    assertThatThrownBy(() -> service.login(new LoginRequest("known", "wrong")))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e ->
                org.assertj.core.api.Assertions.assertThat(e.getErrorCode())
                    .isEqualTo(ErrorCode.LOGIN_FAILED));
    verify(passwords).matches("wrong", "hash");
  }
}
