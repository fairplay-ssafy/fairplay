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
import jakarta.servlet.http.HttpSession;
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

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class SignupConcurrencyTest {

  private static final int REQUEST_COUNT = 4;
  private static final long TIMEOUT_SECONDS = 30;
  private static final SignupOutcome SUCCESS = new SignupOutcome(201, "OK");
  private static final SignupOutcome DUPLICATE = new SignupOutcome(409, "EMAIL_DUPLICATE");

  @Autowired MockMvc mockMvc;
  @Autowired ObjectMapper objectMapper;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired UserRepository userRepository;
  @MockitoSpyBean PasswordEncoder passwordEncoder;

  @Test
  @DisplayName("같은 이메일로 동시에 가입하면 한 요청만 성공하고 나머지는 중복 오류를 반환한다")
  void onlyOneConcurrentSignupSucceeds() throws Exception {
    String email = "signup-concurrency-" + UUID.randomUUID() + "@example.com";
    CountDownLatch ready = new CountDownLatch(REQUEST_COUNT);
    CountDownLatch start = new CountDownLatch(1);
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

    ExecutorService executor = Executors.newFixedThreadPool(REQUEST_COUNT);
    List<Future<SignupResult>> futures = new ArrayList<>();
    List<SignupResult> results = new ArrayList<>();
    try {
      for (int index = 0; index < REQUEST_COUNT; index++) {
        String password = "ConcurrentSignup" + index + "123!";
        SignupRequest request =
            new SignupRequest(email, password, password, "동시가입 " + index, true, index % 2 == 0);
        futures.add(
            executor.submit(
                () -> {
                  ready.countDown();
                  if (!start.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("동시 가입 시작 대기 시간이 초과됐다");
                  }
                  return signup(request, outcomes);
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
    assertThat(winner.session().getAttribute("userId")).isEqualTo(savedUserId);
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

  private SignupResult signup(SignupRequest request, Map<SignupOutcome, Integer> outcomes)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsBytes(request)))
            .andReturn();
    JsonNode response = objectMapper.readTree(result.getResponse().getContentAsByteArray());
    SignupOutcome outcome =
        new SignupOutcome(result.getResponse().getStatus(), response.path("code").asText());
    outcomes.merge(outcome, 1, Integer::sum);
    return new SignupResult(
        request, outcome, response.path("data"), result.getRequest().getSession(false));
  }

  private record SignupOutcome(int status, String code) {}

  private record SignupResult(
      SignupRequest request, SignupOutcome outcome, JsonNode data, HttpSession session) {}
}
