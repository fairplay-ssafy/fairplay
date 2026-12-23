package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 실제 GMS를 부르지 않고 로컬 HTTP 서버로 요청 모양과 실패 처리를 확인한다. */
class GmsLlmClientTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final AtomicInteger calls = new AtomicInteger();
  private final AtomicReference<String> authorization = new AtomicReference<>();
  private final AtomicReference<String> requestBody = new AtomicReference<>();

  private HttpServer server;
  private volatile int status = 200;
  private volatile String responseBody = "";
  private volatile long delayMillis = 0;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/v1/chat/completions",
        exchange -> {
          calls.incrementAndGet();
          authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
          requestBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          try {
            Thread.sleep(delayMillis);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  @Test
  @DisplayName("결론과 목록으로 나눈 답의 줄바꿈을 그대로 둔다")
  void keepsAnswerLineBreaks() throws IOException {
    responseBody =
        completion(
            "{\"answer\":\"1일 전까지 취소할 수 있어요.\\n- 당일 예약은 취소할 수 없어요\","
                + "\"quotes\":[{\"title\":\"취소\",\"excerpt\":\"1일 전까지 취소 가능\"}]}");

    LlmClient.Answer answer = client("test-key").ask("안내문 본문", "취소는 언제까지?");

    assertThat(answer.answer()).isEqualTo("1일 전까지 취소할 수 있어요.\n- 당일 예약은 취소할 수 없어요");
  }

  @Test
  @DisplayName("규칙은 system, 안내문·질문은 user로 보내고 JSON 답을 읽는다")
  void callsChatCompletions() throws IOException {
    responseBody =
        completion("{\"answer\":\"가능해요.\",\"quotes\":[{\"title\":\"주차\",\"excerpt\":\"주차 가능\"}]}");

    LlmClient.Answer answer = client("test-key").ask("안내문 본문", "주차돼요?");

    assertThat(answer)
        .isEqualTo(new LlmClient.Answer("가능해요.", List.of(new LlmClient.Quote("주차", "주차 가능"))));
    assertThat(authorization.get()).isEqualTo("Bearer test-key");
    JsonNode request = mapper.readTree(requestBody.get());
    assertThat(request.path("model").asText()).isEqualTo("test-model");
    assertThat(request.path("temperature").asInt(-1)).isZero();
    assertThat(request.path("response_format").path("type").asText()).isEqualTo("json_object");
    JsonNode system = request.path("messages").path(0);
    JsonNode user = request.path("messages").path(1);
    assertThat(system.path("role").asText()).isEqualTo("system");
    assertThat(system.path("content").asText()).doesNotContain("안내문 본문", "주차돼요?");
    assertThat(user.path("role").asText()).isEqualTo("user");
    assertThat(user.path("content").asText()).contains("안내문 본문", "주차돼요?");
  }

  @Test
  @DisplayName("answer가 null이면 그대로 null로 읽는다")
  void nullAnswer() throws IOException {
    responseBody = completion("{\"answer\":null,\"quotes\":[]}");

    assertThat(client("test-key").ask("안내문", "질문"))
        .isEqualTo(new LlmClient.Answer(null, List.of()));
  }

  @Test
  @DisplayName("키가 비어 있으면 호출하지 않고 INTERNAL_ERROR다")
  void missingKey() {
    assertInternalError(client(" "));
    assertThat(calls).hasValue(0);
  }

  @Test
  @DisplayName("HTTP 오류면 재시도 없이 INTERNAL_ERROR다")
  void httpError() {
    status = 500;

    assertInternalError(client("test-key"));
    assertThat(calls).hasValue(1);
  }

  @Test
  @DisplayName("시간 제한을 넘기면 INTERNAL_ERROR다")
  void timeout() throws IOException {
    responseBody = completion("{\"answer\":null,\"quotes\":[]}");
    delayMillis = 1_000;

    assertInternalError(client("test-key", Duration.ofMillis(200)));
  }

  @Test
  @DisplayName("응답을 해석할 수 없으면 INTERNAL_ERROR다")
  void unreadableResponse() throws IOException {
    for (String body :
        List.of(
            "",
            "not json",
            "{\"choices\":[]}",
            completion("그냥 문장"),
            completion("{\"answer\":\"가능\"}"),
            completion("{\"answer\":\"가능\",\"quotes\":[{\"title\":\"제목\"}]}"))) {
      responseBody = body;

      assertInternalError(client("test-key"));
    }
  }

  private GmsLlmClient client(String apiKey) {
    return client(apiKey, Duration.ofSeconds(5));
  }

  private GmsLlmClient client(String apiKey, Duration timeout) {
    String baseUrl = "http://localhost:" + server.getAddress().getPort() + "/v1";
    return new GmsLlmClient(mapper, baseUrl, "test-model", apiKey, timeout);
  }

  private String completion(String content) throws IOException {
    return mapper.writeValueAsString(
        Map.of("choices", List.of(Map.of("message", Map.of("content", content)))));
  }

  private static void assertInternalError(LlmClient client) {
    assertThatThrownBy(() -> client.ask("안내문", "질문"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INTERNAL_ERROR));
  }
}
