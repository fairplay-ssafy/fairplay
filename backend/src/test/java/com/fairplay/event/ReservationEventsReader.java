package com.fairplay.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

/** 토픽을 처음부터 읽어 특정 eventId의 메시지만 모은다. 다른 테스트가 남긴 메시지에 영향받지 않는다. */
final class ReservationEventsReader {

  private static final Duration TIMEOUT = Duration.ofSeconds(10);

  private ReservationEventsReader() {}

  /** 지금까지 토픽에 쌓인 메시지를 끝까지 읽는다. 컨슈머 그룹을 쓰지 않아 오프셋을 남기지 않는다. */
  static List<ConsumerRecord<String, String>> read(
      String bootstrapServers, String topic, UUID eventId, ObjectMapper objectMapper)
      throws Exception {
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (KafkaConsumer<String, String> consumer =
        new KafkaConsumer<>(
            Map.of("bootstrap.servers", bootstrapServers),
            new StringDeserializer(),
            new StringDeserializer())) {
      List<TopicPartition> partitions =
          consumer.partitionsFor(topic).stream()
              .map(info -> new TopicPartition(topic, info.partition()))
              .toList();
      consumer.assign(partitions);
      consumer.seekToBeginning(partitions);
      Map<TopicPartition, Long> endOffsets = consumer.endOffsets(partitions);

      long deadline = System.nanoTime() + TIMEOUT.toNanos();
      while (partitions.stream().anyMatch(p -> consumer.position(p) < endOffsets.get(p))) {
        if (System.nanoTime() > deadline) {
          throw new IllegalStateException("topic was not read to the end within " + TIMEOUT);
        }
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
          String recordEventId = objectMapper.readTree(record.value()).path("eventId").asText();
          if (eventId.toString().equals(recordEventId)) {
            found.add(record);
          }
        }
      }
    }
    return found;
  }
}
