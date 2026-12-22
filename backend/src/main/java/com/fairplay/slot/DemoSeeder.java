package com.fairplay.slot;

import com.fairplay.facility.FacilityDemoSlotSource;
import com.fairplay.facility.FacilityFeeReviewApplier;
import com.fairplay.user.DemoUserSeeder;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** demo profile 시연 데이터. 시설 적재(FacilitySeedLoader, Order 1) 뒤에 실행한다. 다시 실행해도 중복되지 않는다. */
@Component
@Profile("demo")
@Order(2)
public class DemoSeeder implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(DemoSeeder.class);

  private final FacilityFeeReviewApplier feeReview;
  private final FacilityDemoSlotSource slotSource;
  private final DemoUserSeeder userSeeder;
  private final DemoSlotSeeder slotSeeder;
  private final DemoScenarioSeeder scenarioSeeder;
  private final String snapshotPath;
  private final String reviewPath;
  private final Set<LocalDate> holidays;

  public DemoSeeder(
      FacilityFeeReviewApplier feeReview,
      FacilityDemoSlotSource slotSource,
      DemoUserSeeder userSeeder,
      DemoSlotSeeder slotSeeder,
      DemoScenarioSeeder scenarioSeeder,
      @Value("${fairplay.facility.seed.path:}") String snapshotPath,
      @Value("${fairplay.demo.fee-review-path:}") String reviewPath,
      @Value("${fairplay.demo.holidays:}") String holidays) {
    this.feeReview = feeReview;
    this.slotSource = slotSource;
    this.userSeeder = userSeeder;
    this.slotSeeder = slotSeeder;
    this.scenarioSeeder = scenarioSeeder;
    this.snapshotPath = snapshotPath;
    this.reviewPath = reviewPath;
    this.holidays =
        Arrays.stream(holidays.split(","))
            .map(String::strip)
            .filter(date -> !date.isEmpty())
            .map(LocalDate::parse)
            .collect(Collectors.toUnmodifiableSet());
  }

  @Override
  public void run(ApplicationArguments args) {
    userSeeder.seed();
    if (snapshotPath.isBlank()) {
      log.warn("demo slot seed skipped reason=facility_seed_path_blank");
      return;
    }
    if (!reviewPath.isBlank()) {
      feeReview.apply(Path.of(reviewPath));
    }
    var schedules = slotSource.read(Path.of(snapshotPath));
    slotSeeder.seed(schedules, holidays);
    scenarioSeeder.seed(holidays);
    log.info("demo seed complete spaces={}", schedules.size());
  }
}
