package com.fairplay.facility;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사람이 검수한 값을 시설에 반영한다. 요금은 info_json.fees에 label 단위로, 운영 시간은 info_json.hours 전체를, 사진은 image_path를
 * 바꾼다. 검수 항목에 없는 키는 그대로 둔다.
 *
 * <p>이름+자치구가 같아도 다른 시설일 수 있어, sourceServiceIds를 가진 공간이 있는 시설에만 적용한다.
 */
@Component
@Profile("demo")
public class FacilityFeeReviewApplier {

  private static final Logger log = LoggerFactory.getLogger(FacilityFeeReviewApplier.class);

  private static final Pattern IMAGE_FILE = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*");

  private final ObjectMapper mapper;
  private final NamedParameterJdbcTemplate jdbc;

  public FacilityFeeReviewApplier(ObjectMapper mapper, NamedParameterJdbcTemplate jdbc) {
    this.mapper = mapper;
    this.jdbc = jdbc;
  }

  @Transactional
  public void apply(Path reviewFile) {
    for (JsonNode review : readJson(reviewFile).path("facilities")) {
      // 검수 파일은 원본 장소명으로 적혀 있어 적재할 때와 같은 규칙으로 맞춘다
      String name = FacilityNames.display(review.path("name").asText());
      String area = review.path("area").asText();
      List<String> serviceIds =
          mapper.convertValue(
              review.path("sourceServiceIds"),
              mapper.getTypeFactory().constructCollectionType(List.class, String.class));
      Map<Long, String> targets = new HashMap<>();
      if (serviceIds != null && !serviceIds.isEmpty()) {
        jdbc.query(
            """
            SELECT f.id, f.info_json FROM facility f
            WHERE f.name = :name AND f.area_name = :area
              AND EXISTS (SELECT 1 FROM space s WHERE s.facility_id = f.id
                          AND (s.weekday_svc_id IN (:ids) OR s.weekend_svc_id IN (:ids)))
            FOR UPDATE
            """,
            Map.of("name", name, "area", area, "ids", serviceIds),
            row -> {
              targets.put(row.getLong("id"), row.getString("info_json"));
            });
      }
      if (targets.isEmpty()) {
        log.warn("facility fee review unmatched name={} area={}", name, area);
      }
      if (review.has("fees") || review.has("hours")) {
        targets.forEach(
            (id, info) ->
                jdbc.update(
                    "UPDATE facility SET info_json = CAST(:info AS JSON) WHERE id = :id",
                    Map.of("id", id, "info", merge(info, review))));
      }
      if (review.has("image")) {
        String imagePath = imagePath(review.path("image"));
        for (Long id : targets.keySet()) {
          jdbc.update(
              "UPDATE facility SET image_path = :imagePath WHERE id = :id",
              Map.of("id", id, "imagePath", imagePath));
        }
      }
    }
  }

  private String merge(String infoJson, JsonNode review) {
    try {
      ObjectNode info =
          infoJson == null ? mapper.createObjectNode() : (ObjectNode) mapper.readTree(infoJson);
      if (review.has("fees")) {
        ArrayNode fees = info.withArrayProperty("fees");
        for (JsonNode fee : review.path("fees")) {
          String label = fee.path("label").asText();
          for (int index = fees.size() - 1; index >= 0; index--) {
            if (label.equals(fees.get(index).path("label").asText())) {
              fees.remove(index);
            }
          }
          fees.add(fee.deepCopy());
        }
      }
      if (review.has("hours")) {
        info.set("hours", review.path("hours").deepCopy());
      }
      return mapper.writeValueAsString(info);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("info_json에 검수 값을 반영하지 못했습니다.", exception);
    }
  }

  /** 사진 폴더 밖을 가리키지 못하게, 경로 구분자가 없는 파일명만 받는다. */
  private static String imagePath(JsonNode image) {
    String file = image.path("file").asText();
    if (!IMAGE_FILE.matcher(file).matches()) {
      throw new IllegalStateException("검수 파일의 image.file이 파일명이 아닙니다: " + file);
    }
    return "/images/facility/" + file;
  }

  private JsonNode readJson(Path path) {
    try {
      return mapper.readTree(Files.readAllBytes(path));
    } catch (IOException exception) {
      throw new UncheckedIOException("요금 검수 파일을 읽지 못했습니다.", exception);
    }
  }
}
