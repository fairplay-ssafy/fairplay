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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class KakaoPlaceClientTest {

  private HttpServer server;
  private String addressBody = "{\"documents\":[]}";
  private String keywordBody = "{\"documents\":[]}";
  private int status = 200;

  @BeforeEach
  void start() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/v2/local/search/",
        exchange -> {
          String body =
              exchange.getRequestURI().getPath().endsWith("address.json")
                  ? addressBody
                  : keywordBody;
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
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
  @DisplayName("서울 주소만 구마다 하나씩 준다")
  void onePerDistrictInSeoul() {
    addressBody =
        documents(
            document("서울 강남구 신사동"),
            document("서울 은평구 신사동"),
            document("서울 은평구 신사1동"),
            document("부산 사하구 신사동"));

    assertThat(client().find("신사동"))
        .extracting(PlaceClient.Place::district)
        .containsExactly("강남구", "은평구");
  }

  @Test
  @DisplayName("주소가 없으면 장소 검색의 첫 결과를 쓰고, 둘 다 없으면 비어 있다")
  void fallsBackToKeyword() {
    assertThat(client().find("없는곳")).isEmpty();

    keywordBody = documents(document("서울 강남구 역삼동 858"), document("서울 서초구 서초동"));

    assertThat(client().find("강남역")).containsExactly(new PlaceClient.Place("강남구", 37.5, 127.0));
  }

  @Test
  @DisplayName("호출이 실패하면 INTERNAL_ERROR다")
  void failure() {
    status = 401;

    assertThatThrownBy(() -> client().find("역삼동")).isInstanceOf(BusinessException.class);
  }

  private KakaoPlaceClient client() {
    String baseUrl =
        "http://"
            + InetAddress.getLoopbackAddress().getHostAddress()
            + ":"
            + server.getAddress().getPort();
    return new KakaoPlaceClient(new ObjectMapper(), baseUrl, "key", Duration.ofSeconds(5));
  }

  private static String documents(String... documents) {
    return "{\"documents\":[" + String.join(",", documents) + "]}";
  }

  private static String document(String address) {
    return "{\"address_name\":\"" + address + "\",\"x\":\"127.0\",\"y\":\"37.5\"}";
  }
}
