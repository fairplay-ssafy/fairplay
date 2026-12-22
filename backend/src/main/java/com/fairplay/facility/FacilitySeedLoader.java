package com.fairplay.facility;

import com.fairplay.facility.FacilitySeedConverter.Day;
import com.fairplay.facility.FacilitySeedConverter.SourceService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HashSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
@Profile({"local", "demo"})
@Order(1)
public class FacilitySeedLoader implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(FacilitySeedLoader.class);

  private final ObjectMapper mapper;
  private final FacilitySeedConverter converter;
  private final FacilitySeedStore store;
  private final FacilityNoticeParser noticeParser;
  private final String path;
  private final String sourceUpdatedAt;

  public FacilitySeedLoader(
      ObjectMapper mapper,
      FacilitySeedConverter converter,
      FacilitySeedStore store,
      FacilityNoticeParser noticeParser,
      @Value("${fairplay.facility.seed.path:}") String path,
      @Value("${fairplay.facility.seed.source-updated-at:}") String sourceUpdatedAt) {
    this.mapper = mapper;
    this.converter = converter;
    this.store = store;
    this.noticeParser = noticeParser;
    this.path = path;
    this.sourceUpdatedAt = sourceUpdatedAt;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    if (path.isBlank()) {
      return;
    }
    if (sourceUpdatedAt.isBlank()) {
      throw new IllegalArgumentException("fairplay.facility.seed.source-updated-at 설정이 필요합니다.");
    }
    LocalDate snapshotDate = LocalDate.parse(sourceUpdatedAt);
    var conversion = converter.convert(mapper.readTree(Files.readAllBytes(Path.of(path))));

    conversion
        .held()
        .forEach(
            issue ->
                log.warn(
                    "facility seed held serviceId={} reason={}",
                    issue.serviceId(),
                    issue.reason()));
    conversion
        .failed()
        .forEach(
            issue ->
                log.warn(
                    "facility seed failed serviceId={} reason={}",
                    issue.serviceId(),
                    issue.reason()));
    int succeeded = 0;
    int failed = conversion.failed().size();
    int savedFacilities = 0;
    int parsedFees = 0;
    int completeFees = 0;
    for (var facility : conversion.facilities()) {
      var sources =
          facility.spaces().stream()
              .flatMap(space -> space.sources().stream())
              .filter(source -> source.day() != Day.UNKNOWN)
              .map(SourceService::id)
              .toList();
      try {
        var info = noticeParser.parse(facility);
        JsonNode json = mapper.valueToTree(info);
        store.save(facility, snapshotDate, info.isEmpty() ? null : json.toString());
        succeeded += sources.size();
        savedFacilities++;
        var labels = new HashSet<String>();
        json.path("fees").forEach(fee -> labels.add(fee.path("label").asText()));
        boolean weekday = labels.contains("평일 1시간");
        boolean weekend = labels.contains("주말·공휴일 1시간");
        if (weekday || weekend) {
          parsedFees++;
        }
        if (weekday && weekend) {
          completeFees++;
        }
      } catch (DataAccessException | IllegalStateException exception) {
        failed += sources.size();
        log.error(
            "facility seed failed reason=persistence_error facilityKey={} serviceIds={}",
            facility.location().key(),
            sources,
            exception);
      }
    }
    log.info(
        "facility seed complete total={} excluded={} succeeded={} held={} failed={}",
        conversion.total(),
        conversion.excluded(),
        succeeded,
        conversion.held().size(),
        failed);
    long deferredFacilities =
        conversion.held().stream()
            .map(FacilitySeedConverter.Issue::facilityKey)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .filter(
                key ->
                    conversion.facilities().stream()
                        .noneMatch(facility -> key.equals(facility.location().key())))
            .count();
    log.info(
        "facility fees parsed={} storedFacilities={} complete={} unconfirmed={} deferredFacilities={} ratePercent={}",
        parsedFees,
        savedFacilities,
        completeFees,
        savedFacilities - parsedFees,
        deferredFacilities,
        savedFacilities == 0 ? 0.0 : 100.0 * parsedFees / savedFacilities);
  }
}
