package com.fairplay.facility;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 카카오 로컬 API. 주소 검색(구·동)을 먼저 하고, 없으면 장소 검색(역 이름 등)의 첫 결과를 쓴다. 재시도하지 않는다.
 *
 * <p>실패 로그에는 원인 종류와 HTTP 상태만 남긴다. 키와 검색어는 남기지 않는다.
 */
@Slf4j
@Component
class KakaoPlaceClient implements PlaceClient {

  private static final String SEOUL = "서울";

  private final RestClient restClient;
  private final ObjectMapper objectMapper;
  private final String apiKey;

  KakaoPlaceClient(
      ObjectMapper objectMapper,
      @Value("${fairplay.kakao.base-url}") String baseUrl,
      @Value("${fairplay.kakao.api-key}") String apiKey,
      @Value("${fairplay.kakao.timeout}") Duration timeout) {
    JdkClientHttpRequestFactory requestFactory =
        new JdkClientHttpRequestFactory(
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(timeout)
                .build());
    requestFactory.setReadTimeout(timeout);
    this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    this.objectMapper = objectMapper;
    this.apiKey = apiKey.strip();
  }

  @Override
  public List<Place> find(String name) {
    if (apiKey.isEmpty()) {
      log.error("place search skipped reason=api-key-missing");
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    }
    List<JsonNode> addresses = inSeoulFirst(documents("address", name));
    if (!addresses.isEmpty()) {
      Map<String, Place> byDistrict = new LinkedHashMap<>();
      for (JsonNode document : addresses) {
        Place place = toPlace(document);
        byDistrict.putIfAbsent(place.district(), place);
      }
      return new ArrayList<>(byDistrict.values());
    }
    return inSeoulFirst(documents("keyword", name)).stream().limit(1).map(this::toPlace).toList();
  }

  /** 서울 결과가 있으면 서울만 남긴다. 시설 데이터가 서울 중심이라 다른 지역의 같은 이름은 되묻지 않는다. */
  private static List<JsonNode> inSeoulFirst(List<JsonNode> documents) {
    List<JsonNode> seoul =
        documents.stream()
            .filter(document -> document.path("address_name").asText().startsWith(SEOUL))
            .toList();
    return seoul.isEmpty() ? documents : seoul;
  }

  private List<JsonNode> documents(String kind, String query) {
    byte[] body;
    try {
      body =
          restClient
              .get()
              .uri("/v2/local/search/" + kind + ".json?query={query}", query)
              .header(HttpHeaders.AUTHORIZATION, "KakaoAK " + apiKey)
              .retrieve()
              .body(byte[].class);
    } catch (RestClientResponseException e) {
      log.error("place search failed status={}", e.getStatusCode().value());
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    } catch (RestClientException e) {
      log.error(
          "place search failed cause={}", e.getMostSpecificCause().getClass().getSimpleName());
      throw new BusinessException(ErrorCode.INTERNAL_ERROR);
    }
    try {
      JsonNode documents =
          objectMapper.readTree(body == null ? new byte[0] : body).path("documents");
      if (!documents.isArray()) {
        throw unreadable();
      }
      List<JsonNode> result = new ArrayList<>();
      documents.forEach(result::add);
      return result;
    } catch (IOException e) {
      throw unreadable();
    }
  }

  /** 주소는 "서울 강남구 역삼동"처럼 두 번째 낱말이 구다. */
  private Place toPlace(JsonNode document) {
    String[] words = document.path("address_name").asText().split(" ");
    String district = words.length > 1 ? words[1] : words[0];
    double lat = document.path("y").asDouble(Double.NaN);
    double lng = document.path("x").asDouble(Double.NaN);
    if (Double.isNaN(lat) || Double.isNaN(lng)) {
      throw unreadable();
    }
    return new Place(district, lat, lng);
  }

  private static BusinessException unreadable() {
    log.error("place search response unreadable");
    return new BusinessException(ErrorCode.INTERNAL_ERROR);
  }
}
