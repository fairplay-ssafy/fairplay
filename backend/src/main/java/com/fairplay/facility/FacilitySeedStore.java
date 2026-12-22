package com.fairplay.facility;

import com.fairplay.facility.FacilitySeedConverter.FacilityGroup;
import com.fairplay.facility.FacilitySeedConverter.SpaceGroup;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FacilitySeedStore {

  private static final String UPSERT_FACILITY =
      """
      INSERT INTO facility
        (source_key, name, area_name, lat, lng, phone, pay_type, target_info, open_time,
         close_time, notice_text, source_url, source_updated_at, info_json)
      VALUES
        (:sourceKey, :name, :area, :lat, :lng, :phone, :payType, :target, :openTime,
         :closeTime, :notice, :sourceUrl, :sourceUpdatedAt, CAST(:infoJson AS JSON)) AS incoming
      ON DUPLICATE KEY UPDATE
        name = incoming.name, area_name = incoming.area_name, lat = incoming.lat,
        lng = incoming.lng, phone = incoming.phone, pay_type = incoming.pay_type,
        target_info = incoming.target_info, open_time = incoming.open_time,
        close_time = incoming.close_time, notice_text = incoming.notice_text,
        source_url = incoming.source_url, source_updated_at = incoming.source_updated_at,
        info_json = COALESCE(facility.info_json, incoming.info_json)
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public FacilitySeedStore(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional
  public void save(FacilityGroup facility, LocalDate sourceUpdatedAt, String infoJson) {
    var location = facility.location();
    jdbc.update(
        UPSERT_FACILITY,
        new MapSqlParameterSource()
            .addValue("sourceKey", location.key())
            .addValue("name", location.name())
            .addValue("area", location.area())
            .addValue("lat", location.latitude())
            .addValue("lng", location.longitude())
            .addValue("phone", facility.phone())
            .addValue("payType", facility.payType())
            .addValue("target", facility.targetInfo())
            .addValue("openTime", facility.openTime())
            .addValue("closeTime", facility.closeTime())
            .addValue("notice", facility.notice())
            .addValue("sourceUrl", facility.sourceUrl())
            .addValue("sourceUpdatedAt", sourceUpdatedAt)
            .addValue("infoJson", infoJson));

    // The facility upsert holds its row lock while assigning stable space IDs and numbers.
    long facilityId =
        jdbc.queryForObject(
            "SELECT id FROM facility WHERE source_key = :key",
            Map.of("key", location.key()),
            Long.class);
    List<ExistingSpace> existing =
        jdbc.query(
            "SELECT id, name, sport, space_no FROM space WHERE facility_id = :id",
            Map.of("id", facilityId),
            (row, index) ->
                new ExistingSpace(
                    row.getLong("id"),
                    row.getString("name"),
                    row.getString("sport"),
                    row.getInt("space_no")));
    int nextSpaceNo = existing.stream().mapToInt(ExistingSpace::number).max().orElse(0) + 1;

    for (SpaceGroup space : facility.spaces()) {
      var parameters =
          new MapSqlParameterSource()
              .addValue("facilityId", facilityId)
              .addValue("name", space.name())
              .addValue("sport", space.sport())
              .addValue("weekday", space.weekdayId())
              .addValue("weekend", space.weekendId());
      var matching =
          existing.stream()
              .filter(row -> row.name().equals(space.name()) && row.sport().equals(space.sport()))
              .toList();
      if (matching.size() > 1) {
        throw new IllegalStateException("시설에 이름과 종목이 같은 복수의 공간이 있습니다.");
      }
      if (matching.isEmpty()) {
        jdbc.update(
            """
            INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id, weekend_svc_id)
            VALUES (:facilityId, :name, :spaceNo, :sport, :weekday, :weekend)
            """,
            parameters.addValue("spaceNo", nextSpaceNo++));
      } else {
        jdbc.update(
            """
            UPDATE space SET weekday_svc_id = :weekday, weekend_svc_id = :weekend
            WHERE id = :id
            """,
            parameters.addValue("id", matching.getFirst().id()));
      }
    }
  }

  private record ExistingSpace(long id, String name, String sport, int number) {}
}
