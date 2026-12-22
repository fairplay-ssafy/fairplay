package com.fairplay.metric;

import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import com.fairplay.global.error.InvalidInputData.FieldMessage;
import com.fairplay.metric.domain.EventLog;
import com.fairplay.metric.dto.RecordEventRequest;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 행동 로그를 요청 안에서 바로 event_log에 남긴다. 상태 전이가 아니라서 status_history·outbox는 남기지 않는다.
 *
 * <p>비로그인도 부르는 공개 API라 props는 직렬화한 UTF-8 크기를 {@code fairplay.event-log.props-max-bytes}로 제한한다
 * (adr/78-event-props-size-limit.md).
 */
@Service
public class EventLogService {

  private final EventLogRepository eventLogRepository;
  private final ObjectMapper objectMapper;
  private final int propsMaxBytes;

  public EventLogService(
      EventLogRepository eventLogRepository,
      ObjectMapper objectMapper,
      @Value("${fairplay.event-log.props-max-bytes}") int propsMaxBytes) {
    this.eventLogRepository = eventLogRepository;
    this.objectMapper = objectMapper;
    this.propsMaxBytes = propsMaxBytes;
  }

  /** userId는 세션에서 꺼낸 값이고, 로그인하지 않았으면 null이다. */
  @Transactional
  public void record(Long userId, RecordEventRequest request) {
    String props = serialize(request.props());
    eventLogRepository.save(
        EventLog.builder()
            .userId(userId)
            .sessionId(request.sessionId())
            .name(request.name())
            .props(props)
            .build());
  }

  private String serialize(Map<String, Object> props) {
    if (props == null) {
      return null;
    }
    String json;
    try {
      json = objectMapper.writeValueAsString(props);
    } catch (JsonProcessingException e) {
      throw invalidProps();
    }
    if (json.getBytes(StandardCharsets.UTF_8).length > propsMaxBytes) {
      throw invalidProps();
    }
    return json;
  }

  private BusinessException invalidProps() {
    return new BusinessException(
        ErrorCode.INVALID_INPUT,
        new InvalidInputData(
            List.of(new FieldMessage("props", "props는 " + propsMaxBytes + "바이트 이하여야 해요"))));
  }
}
