package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fairplay.global.error.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GmsToolSelectorTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final AtomicReference<String> requestBody = new AtomicReference<>();
  private HttpServer server;
  private String responseBody;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/chat/completions",
        exchange -> {
          requestBody.set(
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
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
  @DisplayName("도구 호출의 인자를 읽고, 도구 2개와 종목 목록을 보낸다")
  void readsToolCall() {
    responseBody =
        "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"search_facilities\","
            + "\"arguments\":\"{\\\"place\\\":\\\"강남구\\\",\\\"sport\\\":\\\"테니스장\\\"}\"}}]}}]}";

    assertThat(selector("key").select(question()))
        .contains(new ToolSelector.Selection.Search(null, "강남구", "테니스장", null, null));
    assertThat(requestBody.get()).contains("search_facilities", "ask_rules", "테니스장", "2026-12-23");
  }

  @Test
  @DisplayName("도구를 부르지 않으면 비어 있다")
  void noToolCall() {
    responseBody = "{\"choices\":[{\"message\":{\"content\":\"안녕하세요\"}}]}";

    assertThat(selector("key").select(question())).isEmpty();
  }

  @Test
  @DisplayName("키가 없거나 응답을 읽지 못하면 INTERNAL_ERROR다")
  void failures() {
    responseBody = "not-json";

    assertThatThrownBy(() -> selector(" ").select(question()))
        .isInstanceOf(BusinessException.class);
    assertThatThrownBy(() -> selector("key").select(question()))
        .isInstanceOf(BusinessException.class);
  }

  private GmsToolSelector selector(String apiKey) {
    String baseUrl = "http://" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + port();
    return new GmsToolSelector(mapper, baseUrl, "test-model", apiKey, Duration.ofSeconds(5));
  }

  private int port() {
    return server.getAddress().getPort();
  }

  private static ToolSelector.Question question() {
    return new ToolSelector.Question(
        LocalDate.of(2026, 12, 23), null, List.of("테니스장"), List.of(), "강남구 테니스");
  }
}
