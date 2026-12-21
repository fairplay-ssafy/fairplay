package com.fairplay.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.user.domain.User;
import com.fairplay.user.dto.SignupRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SignupConcurrencyTest {

  private static final int REQUEST_COUNT = 4;
  private static final long TIMEOUT_SECONDS = 30;
  private static final SignupOutcome SUCCESS = new SignupOutcome(201, "OK");
  private static final SignupOutcome DUPLICATE = new SignupOutcome(409, "EMAIL_DUPLICATE");

  @Autowired MockMvc mockMvc;
  @Autowired org.springframework.session.MapSessionRepository sessions;
  @Autowired ObjectMapper objectMapper;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired UserRepository userRepository;
  @MockitoSpyBean PasswordEncoder passwordEncoder;

  @Test
  @DisplayName("같은 이메일로 동시에 가입하면 한 요청만 성공하고 나머지는 중복 오류를 반환한다")
  void onlyOneConcurrentSignupSucceeds() throws Exception {
    String email = "signup-concurrency-" + UUID.randomUUID() + "@example.com";
    CountDownLatch encoding = new CountDownLatch(REQUEST_COUNT);
    Map<SignupOutcome, Integer> outcomes = new ConcurrentHashMap<>();

    // UserService의 사전 중복 조회를 모두 통과시킨 뒤 실제 BCrypt 인코딩과 INSERT를 진행한다.
    doAnswer(
            invocation -> {
              encoding.countDown();
              if (!encoding.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("동시 가입 요청이 사전 중복 검사를 모두 통과하지 못했다");
              }
              return invocation.callRealMethod();
            })
        .when(passwordEncoder)
        .encode(any(CharSequence.class));

    List<SignupRequest> requests = new ArrayList<>();
    for (int index = 0; index < REQUEST_COUNT; index++) {
      String password = "ConcurrentSignup" + index + "123!";
      requests.add(
          new SignupRequest(email, password, password, "동시가입 " + index, true, index % 2 == 0));
    }
    List<SignupResult> results = signupConcurrently(requests, outcomes, null);

    assertThat(encoding.getCount()).as("사전 중복 검사를 통과하지 못한 요청 수").isZero();
    assertThat(outcomes)
        .containsExactlyInAnyOrderEntriesOf(Map.of(SUCCESS, 1, DUPLICATE, REQUEST_COUNT - 1));

    List<Long> savedIds =
        jdbcTemplate.queryForList("SELECT id FROM users WHERE email = ?", Long.class, email);
    assertThat(savedIds).hasSize(1);
    Long savedUserId = savedIds.getFirst();
    User savedUser = userRepository.findById(savedUserId).orElseThrow();

    SignupResult winner =
        results.stream()
            .filter(result -> SUCCESS.equals(result.outcome()))
            .findFirst()
            .orElseThrow();
    assertThat(winner.session()).isNotNull();
    assertThat(currentUserId(winner.session())).isEqualTo(savedUserId);
    assertThat(winner.data().path("userId").asLong()).isEqualTo(savedUserId);
    assertThat(winner.data().path("email").asText()).isEqualTo(email);
    assertThat(winner.data().path("name").asText()).isEqualTo(winner.request().name());
    assertThat(savedUser.getName()).isEqualTo(winner.request().name());
    assertThat(savedUser.isNotifyOptIn()).isEqualTo(winner.request().notifyOptIn());
    assertThat(passwordEncoder.matches(winner.request().password(), savedUser.getPasswordHash()))
        .isTrue();

    assertThat(results)
        .filteredOn(result -> DUPLICATE.equals(result.outcome()))
        .allSatisfy(
            result -> {
              assertThat(result.session()).isNull();
              assertThat(
                      passwordEncoder.matches(
                          result.request().password(), savedUser.getPasswordHash()))
                  .isFalse();
            });
  }

  @Test
  @DisplayName("같은 기존 세션을 공유한 서로 다른 가입 요청이 충돌하면 각각 새 세션을 생성한다")
  void concurrentSignupsSharingPreviousSessionCreateSeparateSessions() throws Exception {
    String emailPrefix = "signup-session-" + UUID.randomUUID();
    List<SignupRequest> requests =
        List.of(
            new SignupRequest(
                emailPrefix + "-1@example.com",
                "SharedSession123!",
                "SharedSession123!",
                "동시 세션 가입 1",
                true,
                true),
            new SignupRequest(
                emailPrefix + "-2@example.com",
                "SharedSession456!",
                "SharedSession456!",
                "동시 세션 가입 2",
                true,
                false));
    var previousSession = sessions.createSession();
    previousSession.setAttribute("userId", 99L);
    previousSession.setAttribute("oldAttribute", "old");
    sessions.save(previousSession);
    String previousSessionId = previousSession.getId();
    var previousCookie =
        new jakarta.servlet.http.Cookie(
            "SESSION",
            java.util.Base64.getEncoder()
                .encodeToString(
                    previousSessionId.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    Map<SignupOutcome, Integer> outcomes = new ConcurrentHashMap<>();

    List<SignupResult> results = signupConcurrently(requests, outcomes, previousCookie);

    assertThat(sessions.findById(previousSessionId)).isNull();
    assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of(SUCCESS, requests.size()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE email IN (?, ?)",
                Integer.class,
                requests.get(0).email(),
                requests.get(1).email()))
        .isEqualTo(2);

    for (SignupResult result : results) {
      List<Long> savedIds =
          jdbcTemplate.queryForList(
              "SELECT id FROM users WHERE email = ?", Long.class, result.request().email());
      assertThat(savedIds).hasSize(1);
      Long savedUserId = savedIds.getFirst();
      org.springframework.session.Session session = result.session();
      assertThat(session).isNotNull();
      assertThat(session.getId()).isNotEqualTo(previousSessionId);
      assertThat(currentUserId(session)).isEqualTo(savedUserId);
      assertThat((Object) session.getAttribute("oldAttribute")).isNull();
      assertThat(result.data().path("userId").asLong()).isEqualTo(savedUserId);
      assertThat(result.data().path("email").asText()).isEqualTo(result.request().email());
    }
    assertThat(results).extracting(result -> result.session().getId()).doesNotHaveDuplicates();
  }

  private List<SignupResult> signupConcurrently(
      List<SignupRequest> requests,
      Map<SignupOutcome, Integer> outcomes,
      jakarta.servlet.http.Cookie session)
      throws Exception {
    CountDownLatch ready = new CountDownLatch(requests.size());
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(requests.size());
    List<Future<SignupResult>> futures = new ArrayList<>();
    List<SignupResult> results = new ArrayList<>();
    try {
      for (SignupRequest request : requests) {
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("동시 가입 시작 대기 시간이 초과됐다");
                  }
                  return signup(request, outcomes, session);
                }));
      }

      assertThat(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      for (Future<SignupResult> future : futures) {
        results.add(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
      }
    } finally {
      start.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }
    return results;
  }

  private SignupResult signup(
      SignupRequest request,
      Map<SignupOutcome, Integer> outcomes,
      jakarta.servlet.http.Cookie session)
      throws Exception {
    MockHttpServletRequestBuilder builder =
        post("/api/auth/signup")
            .with(
                org.springframework.security.test.web.servlet.request
                    .SecurityMockMvcRequestPostProcessors.csrf())
            .contentType(MediaType.APPLICATION_JSON)
            .content(objectMapper.writeValueAsBytes(request));
    if (session != null) {
      builder.cookie(session);
    }
    MvcResult result = mockMvc.perform(builder).andReturn();
    JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
    SignupOutcome outcome =
        new SignupOutcome(result.getResponse().getStatus(), response.path("code").asText());
    outcomes.merge(outcome, 1, Integer::sum);
    return new SignupResult(
        request,
        outcome,
        response.path("data"),
        result.getResponse().getCookie("SESSION") == null
            ? null
            : sessions.findById(
                new String(
                    java.util.Base64.getDecoder()
                        .decode(result.getResponse().getCookie("SESSION").getValue()),
                    java.nio.charset.StandardCharsets.UTF_8)));
  }

  private static Long currentUserId(org.springframework.session.Session session) {
    var context =
        (org.springframework.security.core.context.SecurityContext)
            session.getAttribute("SPRING_SECURITY_CONTEXT");
    return ((LoginUser) context.getAuthentication().getPrincipal()).userId();
  }

  private record SignupOutcome(int status, String code) {}

  private record SignupResult(
      SignupRequest request,
      SignupOutcome outcome,
      JsonNode data,
      org.springframework.session.Session session) {}
}
