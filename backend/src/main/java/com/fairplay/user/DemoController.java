package com.fairplay.user;

import com.fairplay.global.response.ApiResponse;
import com.fairplay.user.dto.DemoUsersResponse;
import com.fairplay.user.dto.LoginResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 시연 계정 API. demo profile에서만 뜬다. 그 밖의 profile은 {@link DemoDisabledController}가 404로 답한다. */
@RestController
@Profile("demo")
@RequestMapping("/api/demo")
@RequiredArgsConstructor
public class DemoController {

  private final DemoUserService demoUserService;
  private final SessionLogin sessionLogin;

  @GetMapping("/users")
  public ApiResponse<DemoUsersResponse> users() {
    return ApiResponse.ok(demoUserService.users());
  }

  /** 비밀번호 없이 그 시연 계정으로 세션을 바꾼다. 세션·CSRF 토큰 교체는 일반 로그인과 같은 SessionLogin을 쓴다. */
  @PostMapping("/login/{userId}")
  public ApiResponse<LoginResponse> login(
      @PathVariable Long userId, HttpServletRequest request, HttpServletResponse response) {
    LoginResponse login = demoUserService.login(userId);
    sessionLogin.login(login.userId(), request, response);
    return ApiResponse.ok(login);
  }
}
