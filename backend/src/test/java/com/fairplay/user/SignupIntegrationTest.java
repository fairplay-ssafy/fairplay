package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.global.config.ClockConfig;
import com.fairplay.user.domain.User;
import com.fairplay.user.domain.UserStatus;
import com.fairplay.user.dto.SignupRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, SignupIntegrationTest.FixedClockConfig.class})
@ExtendWith(OutputCaptureExtension.class)
class SignupIntegrationTest {

  private static final Clock FIXED_CLOCK =
      Clock.fixed(Instant.parse("2026-12-19T01:02:03.123456Z"), ClockConfig.SEOUL);

  @TestConfiguration(proxyBeanMethods = false)
  static class FixedClockConfig {

    @Bean
    @Primary
    Clock fixedClock() {
      return FIXED_CLOCK;
    }
  }

  @Autowired MockMvc mockMvc;
  @Autowired org.springframework.session.MapSessionRepository sessions;
  @Autowired ObjectMapper objectMapper;
  @Autowired UserRepository userRepository;
  @Autowired PasswordEncoder passwordEncoder;
  @Autowired JdbcTemplate jdbcTemplate;

  @Test
  @DisplayName("가입에 성공하면 BCrypt 해시와 동의 시각을 저장하고 로그인 세션을 만든다")
  void savesUserAndCreatesSession(CapturedOutput output) throws Exception {
    String email = "signup-success@example.com";
    String password = "SignupIntegration123!";
    String name = "김민수";
    SignupRequest signup = new SignupRequest(email, password, password, name, true, true);

    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .with(
                        org.springframework.security.test.web.servlet.request
                            .SecurityMockMvcRequestPostProcessors.csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(signup)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.code").value("OK"))
            .andExpect(jsonPath("$.data.email").value(email))
            .andExpect(jsonPath("$.data.name").value(name))
            .andReturn();

    var session =
        sessions.findById(
            new String(
                java.util.Base64.getDecoder()
                    .decode(result.getResponse().getCookie("SESSION").getValue()),
                java.nio.charset.StandardCharsets.UTF_8));
    assertThat(session).isNotNull();
    Long userId =
        ((com.fairplay.user.LoginUser)
                ((org.springframework.security.core.context.SecurityContext)
                        session.getAttribute("SPRING_SECURITY_CONTEXT"))
                    .getAuthentication()
                    .getPrincipal())
            .userId();
    assertThat(userId).isNotNull();
    assertThat(
            objectMapper
                .readTree(result.getResponse().getContentAsByteArray())
                .at("/data/userId")
                .asLong())
        .isEqualTo(userId);

    // 트랜잭션 밖에서 다시 조회해 커밋된 사용자와 시각을 확인한다.
    User user = userRepository.findById(userId).orElseThrow();
    assertThat(user.getEmail()).isEqualTo(email);
    assertThat(user.getName()).isEqualTo(name);
    assertThat(user.getPasswordHash()).isNotEqualTo(password).startsWith("$2");
    assertThat(passwordEncoder.matches(password, user.getPasswordHash())).isTrue();
    assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
    assertThat(user.isDemo()).isFalse();
    assertThat(user.isNotifyOptIn()).isTrue();
    LocalDateTime agreedAt = LocalDateTime.now(FIXED_CLOCK);
    assertThat(user.getTermsAgreedAt()).isEqualTo(agreedAt);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT terms_agreed_at FROM users WHERE id = ?", LocalDateTime.class, userId))
        .isEqualTo(agreedAt);
    assertThat(user.getCreatedAt()).isNotNull();
    assertThat(user.getUpdatedAt()).isNotNull();
    assertThat(output.getAll()).doesNotContain(password);
  }

  @Test
  @DisplayName("72바이트 비밀번호는 가입할 수 있고 알림 동의를 생략하면 false로 저장된다")
  void acceptsPasswordAtByteLimitAndDefaultsNotifyOptIn() throws Exception {
    String email = "signup-default-notifications@example.com";
    String password = "abc12345" + "가".repeat(20) + "abcd";
    assertThat(password.getBytes(StandardCharsets.UTF_8)).hasSize(72);
    byte[] body =
        objectMapper.writeValueAsBytes(
            Map.of(
                "email", email,
                "password", password,
                "passwordConfirm", password,
                "name", "김민수",
                "termsAgreed", true));

    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .with(
                        org.springframework.security.test.web.servlet.request
                            .SecurityMockMvcRequestPostProcessors.csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andExpect(status().isCreated())
            .andReturn();

    Long userId =
        ((com.fairplay.user.LoginUser)
                ((org.springframework.security.core.context.SecurityContext)
                        sessions
                            .findById(
                                new String(
                                    java.util.Base64.getDecoder()
                                        .decode(
                                            result.getResponse().getCookie("SESSION").getValue()),
                                    java.nio.charset.StandardCharsets.UTF_8))
                            .getAttribute("SPRING_SECURITY_CONTEXT"))
                    .getAuthentication()
                    .getPrincipal())
            .userId();
    User user = userRepository.findById(userId).orElseThrow();
    assertThat(user.isNotifyOptIn()).isFalse();
    assertThat(passwordEncoder.matches(password, user.getPasswordHash())).isTrue();
  }

  @Test
  @DisplayName("이미 가입한 이메일로 다시 가입하면 409가 반환되고 사용자 한 명만 남는다")
  void rejectsDuplicateEmail(CapturedOutput output) throws Exception {
    String email = "signup-duplicate@example.com";
    String firstPassword = "FirstSignup123!";
    String secondPassword = "SecondSignup456!";
    SignupRequest firstSignup =
        new SignupRequest(email, firstPassword, firstPassword, "김민수", true, false);
    SignupRequest secondSignup =
        new SignupRequest(email, secondPassword, secondPassword, "박지은", true, true);

    mockMvc
        .perform(
            post("/api/auth/signup")
                .with(
                    org.springframework.security.test.web.servlet.request
                        .SecurityMockMvcRequestPostProcessors.csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsBytes(firstSignup)))
        .andExpect(status().isCreated());
    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .with(
                        org.springframework.security.test.web.servlet.request
                            .SecurityMockMvcRequestPostProcessors.csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(secondSignup)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("EMAIL_DUPLICATE"))
            .andReturn();

    assertThat(result.getRequest().getSession(false)).isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email = ?", Integer.class, email))
        .isEqualTo(1);
    String passwordHash =
        jdbcTemplate.queryForObject(
            "SELECT password_hash FROM users WHERE email = ?", String.class, email);
    assertThat(passwordEncoder.matches(firstPassword, passwordHash)).isTrue();
    assertThat(passwordEncoder.matches(secondPassword, passwordHash)).isFalse();
    assertThat(output.getAll()).doesNotContain(firstPassword, secondPassword);
  }
}
