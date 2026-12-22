package com.fairplay.facility;

import com.fairplay.facility.FacilitySeedConverter.Day;
import com.fairplay.facility.FacilitySeedConverter.SourceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

@Component
@Profile({"local", "demo"})
public class FacilitySeedLoader implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(FacilitySeedLoader.class);

  private final ObjectMapper mapper;
  private final FacilitySeedConverter converter;
  private final FacilitySeedStore store;
  private final String path;
  private final String sourceUpdatedAt;

  public FacilitySeedLoader(
      ObjectMapper mapper,
      FacilitySeedConverter converter,
      FacilitySeedStore store,
      @Value("${fairplay.facility.seed.path:}") String path,
      @Value("${fairplay.facility.seed.source-updated-at:}") String sourceUpdatedAt) {
    this.mapper = mapper;
    this.converter = converter;
    this.store = store;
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
    for (var facility : conversion.facilities()) {
      var sources =
          facility.spaces().stream()
              .flatMap(space -> space.sources().stream())
              .filter(source -> source.day() != Day.UNKNOWN)
              .map(SourceService::id)
              .toList();
      try {
        store.save(facility, snapshotDate);
        succeeded += sources.size();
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
  }
}
