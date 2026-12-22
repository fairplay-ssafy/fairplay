package com.fairplay.slot;

import com.fairplay.facility.FacilityDemoSlotSource.SpaceSchedule;
import com.fairplay.facility.FacilityDemoSlotSource.Window;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * demo 슬롯: 오늘부터 7일 뒤까지, 운영 구간 안 2시간 단위. 이미 있는 (space_id, start_at)은 바꾸지 않는다. 앞으로 시작할 정원 10 슬롯(부하
 * 테스트용)이 없으면 아직 없는 자리 하나를 정원 10으로 먼저 만든다.
 */
@Service
@Profile("demo")
public class DemoSlotSeeder {

  private static final Logger log = LoggerFactory.getLogger(DemoSlotSeeder.class);

  private static final int SLOT_MINUTES = 120;
  static final int DAYS = 8;
  private static final int LOAD_TEST_CAPACITY = 10;
  private static final String INSERT_SQL =
      """
      INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining)
      VALUES (?, ?, ?, ?, ?, ?)
      ON DUPLICATE KEY UPDATE id = id
      """;

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public DemoSlotSeeder(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Transactional
  public void seed(List<SpaceSchedule> schedules, Set<LocalDate> holidays) {
    LocalDate today = LocalDate.now(clock);
    List<Object[]> rows = new ArrayList<>();
    for (int offset = 0; offset < DAYS; offset++) {
      LocalDate date = today.plusDays(offset);
      boolean weekend = isWeekendOrHoliday(date, holidays);
      for (SpaceSchedule schedule : schedules) {
        Integer fee = weekend ? schedule.weekendHourlyFee() : schedule.weekdayHourlyFee();
        if (fee == null) {
          continue;
        }
        int price = Math.multiplyExact(fee, 2);
        for (Window window : weekend ? schedule.weekend() : schedule.weekday()) {
          for (int start = window.open();
              start + SLOT_MINUTES <= window.close();
              start += SLOT_MINUTES) {
            LocalDateTime startAt = date.atStartOfDay().plusMinutes(start);
            rows.add(
                new Object[] {
                  schedule.spaceId(), startAt, startAt.plusMinutes(SLOT_MINUTES), price
                });
          }
        }
      }
    }
    seedLoadTestSlot(rows);
    jdbc.batchUpdate(
        INSERT_SQL,
        rows.stream().map(row -> new Object[] {row[0], row[1], row[2], row[3], 1, 1}).toList());
  }

  static boolean isWeekendOrHoliday(LocalDate date, Set<LocalDate> holidays) {
    return date.getDayOfWeek() == DayOfWeek.SATURDAY
        || date.getDayOfWeek() == DayOfWeek.SUNDAY
        || holidays.contains(date);
  }

  /** 유료 자리를 먼저, 그중 가장 늦게 시작하는 것을 고른다. 일반 슬롯보다 먼저 넣어야 정원 10이 남는다. */
  private void seedLoadTestSlot(List<Object[]> rows) {
    LocalDateTime now = LocalDateTime.now(clock);
    int upcoming =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM slot WHERE capacity = ? AND start_at > ?",
            Integer.class,
            LOAD_TEST_CAPACITY,
            now);
    if (upcoming > 0) {
      return;
    }
    Set<SlotKey> existing =
        new HashSet<>(
            jdbc.query(
                "SELECT space_id, start_at FROM slot WHERE start_at > ?",
                (row, n) -> new SlotKey(row.getLong(1), row.getObject(2, LocalDateTime.class)),
                now));
    Comparator<Object[]> preference =
        Comparator.<Object[], Boolean>comparing(row -> (int) row[3] > 0)
            .thenComparing(row -> (LocalDateTime) row[1])
            .thenComparing(row -> (long) row[0], Comparator.reverseOrder());
    rows.stream()
        .filter(row -> ((LocalDateTime) row[1]).isAfter(now))
        .filter(row -> !existing.contains(new SlotKey((long) row[0], (LocalDateTime) row[1])))
        .max(preference)
        .ifPresentOrElse(
            row ->
                jdbc.update(
                    INSERT_SQL,
                    row[0],
                    row[1],
                    row[2],
                    row[3],
                    LOAD_TEST_CAPACITY,
                    LOAD_TEST_CAPACITY),
            () -> log.warn("demo load test slot skipped reason=no_new_slot_position"));
  }

  private record SlotKey(long spaceId, LocalDateTime startAt) {}
}
