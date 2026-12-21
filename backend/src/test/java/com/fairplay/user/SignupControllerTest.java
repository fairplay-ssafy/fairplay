package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.global.config.ClockConfig;
import com.fairplay.global.config.ServerTimeHeaderFilter;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.user.dto.SignupRequest;
import com.fairplay.user.dto.SignupResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(
    controllers = AuthController.class,
    properties = {
      "logging.level.org.springframework.web.servlet.mvc.method.annotation=TRACE",
      "logging.level.org.springframework.web.method.support=TRACE"
    })
@Import({
  ClockConfig.class,
  ServerTimeHeaderFilter.class,
  com.fairplay.global.config.SecurityConfig.class,
  com.fairplay.user.SessionLogin.class
})
@ExtendWith(OutputCaptureExtension.class)
class SignupControllerTest {

  private static final String EMAIL = "signup@example.com";
  private static final String PASSWORD = "SignupTest123!";
  private static final String NAME = "김민수";

  @Autowired MockMvc mockMvc;
  @Autowired ObjectMapper objectMapper;
  @MockitoBean UserService userService;

  @Test
  @DisplayName("가입에 성공하면 201 응답과 새 로그인 세션을 만든다")
  void createsSessionAfterSignup(CapturedOutput output) throws Exception {
    SignupRequest signup = new SignupRequest(EMAIL, PASSWORD, PASSWORD, NAME, true, true);
    given(userService.signup(signup)).willReturn(new SignupResponse(17L, EMAIL, NAME));
    MockHttpSession previousSession = new MockHttpSession();
    previousSession.setAttribute("userId", 3L);
    previousSession.setAttribute("oldAttribute", "old");
    String previousSessionId = previousSession.getId();

    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .with(
                        org.springframework.security.test.web.servlet.request
                            .SecurityMockMvcRequestPostProcessors.csrf())
                    .session(previousSession)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(signup)))
            .andExpect(status().isCreated())
            .andExpect(header().exists(ServerTimeHeaderFilter.HEADER))
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.message").doesNotExist())
            .andExpect(jsonPath("$.data.userId").value(17))
            .andExpect(jsonPath("$.data.email").value(EMAIL))
            .andExpect(jsonPath("$.data.name").value(NAME))
            .andExpect(jsonPath("$.data.password").doesNotExist())
            .andExpect(jsonPath("$.data.passwordConfirm").doesNotExist())
            .andExpect(
                request()
                    .sessionAttribute(
                        "SPRING_SECURITY_CONTEXT", org.hamcrest.Matchers.notNullValue()))
            .andReturn();

    assertThat(previousSession.isInvalid()).isTrue();
    assertThat(result.getRequest().getSession(false).getId()).isNotEqualTo(previousSessionId);
    assertThat(result.getRequest().getSession(false).getAttribute("oldAttribute")).isNull();
    assertThat(signup.toString()).doesNotContain(PASSWORD);
    assertThat(output.getAll()).doesNotContain(PASSWORD);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("invalidRequests")
  @DisplayName("입력 규칙을 위반하면 400과 해당 필드의 오류를 반환한다")
  void rejectsInvalidInput(String description, SignupRequest signup, String field)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .with(
                        org.springframework.security.test.web.servlet.request
                            .SecurityMockMvcRequestPostProcessors.csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(signup)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
            .andExpect(jsonPath("$.data.fields[*].field", hasItem(field)))
            .andReturn();

    assertThat(result.getRequest().getSession(false)).isNull();
    verifyNoInteractions(userService);
  }

  static Stream<Arguments> invalidRequests() {
    String longEmail =
        "a".repeat(64)
            + "@"
            + "b".repeat(60)
            + "."
            + "c".repeat(60)
            + "."
            + "d".repeat(60)
            + ".examplex";
    String longPassword = "abc12345" + "가".repeat(22);

    return Stream.of(
        Arguments.of(
            "이메일 형식 오류",
            new SignupRequest("invalid-email", PASSWORD, PASSWORD, NAME, true, false),
            "email"),
        Arguments.of(
            "이메일 최대 길이 초과",
            new SignupRequest(longEmail, PASSWORD, PASSWORD, NAME, true, false),
            "email"),
        Arguments.of(
            "비밀번호 8자 미만",
            new SignupRequest(EMAIL, "abc123", "abc123", NAME, true, false),
            "password"),
        Arguments.of(
            "비밀번호 숫자 누락",
            new SignupRequest(EMAIL, "abcdefghijkl", "abcdefghijkl", NAME, true, false),
            "password"),
        Arguments.of(
            "비밀번호 영문 누락",
            new SignupRequest(EMAIL, "12345678", "12345678", NAME, true, false),
            "password"),
        Arguments.of(
            "비밀번호 UTF-8 최대 바이트 초과",
            new SignupRequest(EMAIL, longPassword, longPassword, NAME, true, false),
            "password"),
        Arguments.of(
            "비밀번호 확인 누락",
            new SignupRequest(EMAIL, PASSWORD, null, NAME, true, false),
            "passwordConfirm"),
        Arguments.of(
            "이름 공백", new SignupRequest(EMAIL, PASSWORD, PASSWORD, " ", true, false), "name"),
        Arguments.of(
            "이름 최대 길이 초과",
            new SignupRequest(EMAIL, PASSWORD, PASSWORD, "김".repeat(51), true, false),
            "name"),
        Arguments.of(
            "약관 미동의",
            new SignupRequest(EMAIL, PASSWORD, PASSWORD, NAME, false, false),
            "termsAgreed"));
  }

  @Test
  @DisplayName("필수 필드를 생략하면 누락된 모든 필드의 오류를 반환한다")
  void reportsMissingFields() throws Exception {
    mockMvc
        .perform(
            post("/api/auth/signup")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(
            jsonPath(
                "$.data.fields[*].field",
                hasItems("email", "password", "passwordConfirm", "name", "termsAgreed")));

    verifyNoInteractions(userService);
  }

  @Test
  @DisplayName("비밀번호가 서로 다르면 확인 필드 오류를 반환하고 평문은 로그에 남지 않는다")
  void reportsPasswordMismatchWithoutLoggingPasswords(CapturedOutput output) throws Exception {
    String passwordConfirm = "OtherSignupTest123!";
    SignupRequest signup = new SignupRequest(EMAIL, PASSWORD, passwordConfirm, NAME, true, false);

    mockMvc
        .perform(
            post("/api/auth/signup")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(signup)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(
            jsonPath(
                "$.data.fields[?(@.field == 'passwordConfirm')].message", hasItem("비밀번호가 서로 달라요")));

    assertThat(signup.toString()).doesNotContain(PASSWORD, passwordConfirm);
    assertThat(output.getAll()).doesNotContain(PASSWORD, passwordConfirm);
    verifyNoInteractions(userService);
  }

  @Test
  @DisplayName("이미 가입한 이메일이면 409를 반환하고 이전 세션을 유지한다")
  void duplicateEmailDoesNotReplaceSession() throws Exception {
    SignupRequest signup = new SignupRequest(EMAIL, PASSWORD, PASSWORD, NAME, true, false);
    given(userService.signup(signup)).willThrow(new BusinessException(ErrorCode.EMAIL_DUPLICATE));
    MockHttpSession previousSession = new MockHttpSession();
    previousSession.setAttribute("userId", 3L);

    mockMvc
        .perform(
            post("/api/auth/signup")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.csrf())
                .session(previousSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(signup)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.code").value("EMAIL_DUPLICATE"))
        .andExpect(jsonPath("$.message").value(ErrorCode.EMAIL_DUPLICATE.getMessage()))
        .andExpect(request().sessionAttribute("userId", 3L));

    assertThat(previousSession.isInvalid()).isFalse();
  }
}
