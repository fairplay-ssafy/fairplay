package com.fairplay.slot;

import com.fairplay.facility.FacilityDemoSlotSource.SpaceSchedule;
import com.fairplay.facility.FacilityDemoSlotSource.Window;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** demo 슬롯: 오늘부터 7일 뒤까지, 운영 구간 안 2시간 단위. 이미 있는 (space_id, start_at)은 바꾸지 않는다. */
@Service
@Profile("demo")
public class DemoSlotSeeder {

  private static final int SLOT_MINUTES = 120;
  private static final int DAYS = 8;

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
      boolean weekend =
          date.getDayOfWeek() == DayOfWeek.SATURDAY
              || date.getDayOfWeek() == DayOfWeek.SUNDAY
              || holidays.contains(date);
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
    jdbc.batchUpdate(
        """
        INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining)
        VALUES (?, ?, ?, ?, 1, 1)
        ON DUPLICATE KEY UPDATE id = id
        """,
        rows);
  }
}
