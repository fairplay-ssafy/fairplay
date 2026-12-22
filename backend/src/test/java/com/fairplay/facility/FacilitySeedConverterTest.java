package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;

import com.fairplay.facility.FacilitySeedConverter.Day;
import com.fairplay.facility.FacilitySeedConverter.Issue;
import com.fairplay.facility.FacilitySeedConverter.SourceService;
import com.fairplay.facility.FacilitySeedConverter.SpaceGroup;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class FacilitySeedConverterTest {

  private final ObjectMapper mapper = new ObjectMapper();
  private final FacilitySeedConverter converter = new FacilitySeedConverter();

  @Test
  @DisplayName("접수중인 코트별 원본만 묶고 요일별 대표 ID와 모든 원본을 남긴다")
  void groupsActiveRowsAtPhysicalCourt() {
    var snapshot = mapper.createObjectNode();
    var rows = snapshot.putArray("DATA");
    rows.add(row("Z", "테니스장 A코트 (평일 09시~17시)", "접수중"));
    rows.add(row("A", "테니스장 A코트 (평일 07시~09시)", "접수중").put("v_min", "07:00"));
    rows.add(row("W", "테니스장 A코트 (주말·공휴일)", "접수중").put("v_max", "24:00"));
    rows.add(row("B", "테니스장 B코트 (평일)", "접수중"));
    rows.add(row("U", "테니스장 A코트 (조명)", "접수중"));
    rows.add(row("X", "테니스장 C코트 (평일)", "접수종료"));

    var result = converter.convert(snapshot);
    assertThat(result.total()).isEqualTo(6);
    assertThat(result.excluded()).isEqualTo(1);
    assertThat(result.failed()).isEmpty();
    assertThat(result.held()).extracting(Issue::serviceId).containsExactly("U");
    assertThat(result.facilities())
        .singleElement()
        .satisfies(
            facility -> {
              assertThat(facility.location().key()).isEqualTo("시민공원|37.0123|127.0123");
              assertThat(facility.openTime()).isEqualTo("07:00");
              assertThat(facility.closeTime()).isEqualTo("24:00");
              assertThat(facility.notice()).isEqualTo("원본 & 안내");
              assertThat(facility.spaces()).hasSize(2);
              var court = facility.spaces().getFirst();
              assertThat(court.weekdayId()).isEqualTo("A");
              assertThat(court.weekendId()).isEqualTo("W");
              assertThat(court.sources())
                  .extracting(SourceService::id)
                  .containsExactly("A", "U", "W", "Z");
              assertThat(court.sources().get(1).day()).isEqualTo(Day.UNKNOWN);
              assertThat(court.sources().getFirst().raw().path("dtlcont").asText())
                  .isEqualTo("<b>원본 &amp; 안내</b>");
            });
  }

  @Test
  @DisplayName("운영 시간과 조명 선택을 합치고 물리 코트 표기는 유지한다")
  void keepsNumberedAndIndoorOutdoorCourtsSeparate() {
    var snapshot = mapper.createObjectNode();
    var rows = snapshot.putArray("DATA");
    rows.add(row("A", "테니스장 실내 A코트-평일(야간사용)", "접수중"));
    rows.add(row("B", "테니스장 실내 A코트 (월-금) (조명 사용)", "접수중"));
    rows.add(row("C", "테니스장 야외 A코트 (평일)", "접수중"));
    rows.add(row("D", "테니스장 (1) (평일)", "접수중"));
    rows.add(row("E", "테니스장 (2) (평일)", "접수중"));

    var result = converter.convert(snapshot);
    assertThat(result.facilities())
        .singleElement()
        .satisfies(
            facility -> {
              assertThat(facility.spaces()).hasSize(4);
              assertThat(facility.spaces().stream().filter(space -> space.name().contains("실내")))
                  .singleElement()
                  .satisfies(
                      space ->
                          assertThat(space.sources())
                              .extracting(SourceService::id)
                              .containsExactly("A", "B"));
            });
  }

  @Test
  @DisplayName("요일 불명 후보는 확인된 코트의 원본에 남기고 혼합 요금은 적재 보류한다")
  void returnsUncertainOriginalRowsForReview() {
    var snapshot = mapper.createObjectNode();
    var rows = snapshot.putArray("DATA");
    rows.add(row("A", "테니스장 A코트 (평일)", "접수중"));
    rows.add(row("B", "테니스장 A코트", "접수중"));
    rows.add(row("F", "테니스장 A코트 (평일)", "접수중").put("placenm", "공원2").put("payatnm", "무료"));
    rows.add(row("P", "테니스장 A코트 (주말)", "접수중").put("placenm", "공원2"));
    rows.add(row("Y", "테니스장 A코트 (평일)", "접수중").put("y", ""));

    var result = converter.convert(snapshot);
    assertThat(result.facilities())
        .singleElement()
        .satisfies(
            facility ->
                assertThat(facility.spaces().getFirst().sources())
                    .extracting(SourceService::id)
                    .containsExactly("A", "B"));
    assertThat(result.held())
        .extracting(Issue::serviceId)
        .containsExactlyInAnyOrder("B", "F", "P", "Y");
    assertThat(result.held())
        .allSatisfy(
            issue -> assertThat(issue.raw().path("svcid").asText()).isEqualTo(issue.serviceId()));
  }

  @Test
  @DisplayName("원본 757행을 대조하고 운영 시간대가 다른 서비스가 물리 코트마다 한 공간에 남는다")
  void accountsForSnapshot() throws IOException {
    var source = Path.of("..", "data", "raw", "서울시 체육시설 공공서비스예약 정보.json");
    try (var stream = Files.newInputStream(source)) {
      var result = converter.convert(mapper.readTree(stream));
      long succeeded =
          result.facilities().stream()
              .flatMap(facility -> facility.spaces().stream())
              .flatMap(space -> space.sources().stream())
              .filter(row -> row.day() != Day.UNKNOWN)
              .count();
      assertThat(result.total()).isEqualTo(757);
      assertThat(result.excluded()).isEqualTo(249);
      assertThat(succeeded + result.held().size() + result.failed().size()).isEqualTo(508);
      assertThat(
              result.facilities().stream()
                  .filter(facility -> facility.location().name().contains("신도림"))
                  .flatMap(facility -> facility.spaces().stream())
                  .filter(space -> space.name().contains("B코트")))
          .anySatisfy(
              space ->
                  assertThat(
                          space.sources().stream()
                              .filter(row -> row.day() == Day.WEEKDAY)
                              .map(SourceService::id))
                      .contains(
                          "S261109093917123957", "S261109094243185388", "S261109100102332439"));

      var gwangnaru = spacesAt(result, "광나루 한강공원 테니스장");
      assertThat(gwangnaru)
          .extracting(SpaceGroup::name)
          .containsExactly(
              "광나루 한강공원 테니스장 3번 코트",
              "광나루 한강공원 테니스장 4번 코트",
              "광나루 한강공원 테니스장 5번 코트",
              "광나루 한강공원 테니스장 6번 코트",
              "광나루 한강공원 테니스장 7번 코트");
      assertThat(gwangnaru)
          .allSatisfy(
              space -> {
                assertThat(space.weekdayId()).isNotNull();
                assertThat(space.weekendId()).isNotNull();
                assertThat(space.sources())
                    .extracting(SourceService::day)
                    .containsExactlyInAnyOrder(Day.WEEKDAY, Day.WEEKDAY, Day.WEEKEND);
              });

      assertThat(spacesAt(result, "한남테니스장"))
          .filteredOn(space -> space.name().equals("한남테니스장 3번코트"))
          .singleElement()
          .satisfies(
              space ->
                  assertThat(space.sources())
                      .extracting(SourceService::id)
                      .containsExactly("S261112140247690393", "S261112140459041078"));
      assertThat(spacesAt(result, "장충테니스장"))
          .filteredOn(space -> space.name().equals("장충테니스장 8번코트"))
          .singleElement()
          .satisfies(
              space ->
                  assertThat(space.sources())
                      .extracting(SourceService::id)
                      .contains("S261130085901193914", "S261130093317693434"));
      assertSingleCourt(
          result,
          "동부도로사업소 테니스장",
          "동부 도로사업소 테니스장 A코트",
          "S261209113428581823",
          "S261209113805666280",
          "S261209114320063482");
      assertSingleCourt(
          result,
          "남부도로사업소 테니스장",
          "남부 도로사업소 테니스장 A코트",
          "S261209114853898214",
          "S261209115058182977",
          "S261209115224554842");
      assertSingleCourt(
          result,
          "잠원한강테니스장",
          "잠원 한강공원 테니스장 1번 코트",
          "S261124105201855709",
          "S261124110049168369",
          "S261124111545318126");
      assertSingleCourt(
          result, "동작구 테니스장", "동작테니스장 5번코트", "S261115210721787170", "S261115223234982019");
      assertSingleCourt(
          result, "월곡테니스장", "월곡테니스장 1번 코트", "S261118104552210588", "S261118105127025641");
      assertSingleCourt(
          result, "가좌테니스장", "가좌테니스장 B코트", "S261209111433556358", "S261209111926388896");

      assertThat(result.held())
          .filteredOn(
              issue ->
                  List.of("S251125135636225142", "S261124131506641572").contains(issue.serviceId()))
          .hasSize(2)
          .extracting(Issue::spaceName)
          .containsOnly("중랑물재생센터 배드민턴장 3번코트");
    }
  }

  private static void assertSingleCourt(
      FacilitySeedConverter.Conversion result, String facility, String court, String... ids) {
    var expectedIds = List.of(ids);
    assertThat(spacesAt(result, facility))
        .filteredOn(
            space -> space.sources().stream().anyMatch(row -> expectedIds.contains(row.id())))
        .singleElement()
        .satisfies(
            space -> {
              assertThat(space.name()).isEqualTo(court);
              assertThat(space.sources()).extracting(SourceService::id).contains(ids);
            });
  }

  private static List<SpaceGroup> spacesAt(
      FacilitySeedConverter.Conversion result, String facilityName) {
    return result.facilities().stream()
        .filter(facility -> facility.location().name().equals(facilityName))
        .flatMap(facility -> facility.spaces().stream())
        .toList();
  }

  private ObjectNode row(String id, String title, String state) {
    return mapper
        .createObjectNode()
        .put("svcstatnm", state)
        .put("svcid", id)
        .put("svcnm", title)
        .put("placenm", "시민공원")
        .put("areanm", "구로구")
        .put("minclassnm", "테니스장")
        .put("payatnm", "유료")
        .put("y", "37.01234")
        .put("x", "127.01231")
        .put("v_min", "09:00")
        .put("v_max", "17:00")
        .put("dtlcont", "<b>원본 &amp; 안내</b>");
  }
}
