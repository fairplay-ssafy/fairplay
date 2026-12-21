package com.fairplay.user;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import com.fairplay.global.error.InvalidInputData.FieldMessage;
import com.fairplay.global.response.ApiResponse;
import com.fairplay.user.dto.SignupRequest;
import com.fairplay.user.dto.SignupResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

  private static final int MAX_PASSWORD_BYTES = 72;
  private static final Pattern PASSWORD_PATTERN =
      Pattern.compile("(?s)(?=.*[A-Za-z])(?=.*[0-9]).{8,}");

  private final UserService userService;
  private final Validator validator;
  private final SessionLogin sessionLogin;

  @PostMapping("/signup")
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<SignupResponse> signup(
      @RequestBody SignupRequest request,
      HttpServletRequest servletRequest,
      jakarta.servlet.http.HttpServletResponse servletResponse) {
    validate(request);
    SignupResponse response = userService.signup(request);

    sessionLogin.login(response.userId(), servletRequest, servletResponse);

    return ApiResponse.ok(response);
  }

  @PostMapping("/login")
  public ApiResponse<com.fairplay.user.dto.LoginResponse> login(
      @RequestBody com.fairplay.user.dto.LoginRequest request,
      HttpServletRequest servletRequest,
      jakarta.servlet.http.HttpServletResponse servletResponse) {
    var response = userService.login(request);
    sessionLogin.login(response.userId(), servletRequest, servletResponse);
    return ApiResponse.ok(response);
  }

  @PostMapping("/logout")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void logout(
      HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response) {
    var session = request.getSession(false);
    if (session != null) session.invalidate();
    org.springframework.security.core.context.SecurityContextHolder.clearContext();
    org.springframework.security.web.csrf.CookieCsrfTokenRepository.withHttpOnlyFalse()
        .saveToken(null, request, response);
  }

  private void validate(SignupRequest request) {
    List<FieldMessage> fields = new ArrayList<>();
    validator
        .validate(request)
        .forEach(
            violation ->
                fields.add(
                    new FieldMessage(
                        violation.getPropertyPath().toString(), violation.getMessage())));
    validatePasswords(request, fields);
    if (!fields.isEmpty()) {
      throw new BusinessException(ErrorCode.INVALID_INPUT, new InvalidInputData(fields));
    }
  }

  // 비밀번호는 검증 실패의 rejectedValue나 예외 메시지에 포함되지 않도록 직접 검사한다.
  private static void validatePasswords(SignupRequest request, List<FieldMessage> fields) {
    String password = request.password();
    if (password == null || password.isBlank()) {
      fields.add(new FieldMessage("password", "비밀번호를 입력해 주세요"));
    } else if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
      fields.add(new FieldMessage("password", "비밀번호는 UTF-8 기준 72바이트 이하여야 해요"));
    } else if (!PASSWORD_PATTERN.matcher(password).matches()) {
      fields.add(new FieldMessage("password", "비밀번호는 영문과 숫자를 포함해 8자 이상이어야 해요"));
    }

    String passwordConfirm = request.passwordConfirm();
    if (passwordConfirm == null || passwordConfirm.isBlank()) {
      fields.add(new FieldMessage("passwordConfirm", "비밀번호 확인을 입력해 주세요"));
    } else if (!passwordConfirm.equals(password)) {
      fields.add(new FieldMessage("passwordConfirm", "비밀번호가 서로 달라요"));
    }
  }
}
