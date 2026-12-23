package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fairplay.TestcontainersConfiguration;
import com.fairplay.facility.dto.FacilityListResponse;
import com.fairplay.facility.dto.FacilitySummaryResponse;
import com.fairplay.facility.dto.SearchFacilitiesRequest;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import com.fairplay.global.error.InvalidInputData;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 요약의 "오늘"과 "지난 슬롯"은 DB 시각(CURDATE·NOW(6))으로 판정하므로, 서비스 호출은 DB 시각을 {@link #DB_NOW}로 고정한 연결에서
 * 한다. 슬롯 시각은 그 기준의 절대 시각으로 넣는다.
 *
 * <p>로그인은 {@code csrf()}·{@code authentication()} 대신 실제 회원가입 세션으로 만든다 (backend/AGENTS.md 테스트, {@code
 * EventLogIntegrationTest}).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class FacilitySearchIntegrationTest {

  private static final String DB_NOW = "2030-06-15 12:00:00";
  private static final LocalDate TODAY = LocalDate.parse("2030-06-15");
  private static final LocalDate TOMORROW = TODAY.plusDays(1);
  private static final String TODAY_PAST = "2030-06-15 10:00:00";
  private static final String TODAY_LATER = "2030-06-15 14:00:00";
  private static final String TODAY_EVENING = "2030-06-15 18:00:00";
  private static final String TOMORROW_MORNING = "2030-06-16 08:00:00";
  private static final String EMAIL_PREFIX = "facility-search-";

  /** application.yml의 fairplay.search 기본 좌표. */
  private static final double DEFAULT_LAT = 37.5665;

  private static final double DEFAULT_LNG = 126.9780;

  @Autowired FacilityService facilityService;
  @Autowired MockMvc mockMvc;
  @Autowired JdbcTemplate jdbcTemplate;
  @Autowired TransactionTemplate transactionTemplate;

  private int sequence;

  @BeforeEach
  void setUp() {
    cleanUp();
  }

  /** favorite·waitlist가 users·facility를 참조하므로, 컨텍스트를 함께 쓰는 다른 테스트가 지울 수 있게 남기지 않는다. */
  @AfterEach
  void cleanUp() {
    for (String table :
        List.of(
            "favorite",
            "notification",
            "payment",
            "reservation",
            "waitlist",
            "slot",
            "space",
            "facility")) {
      jdbcTemplate.update("DELETE FROM " + table);
    }
    jdbcTemplate.update(
        "DELETE FROM event_log WHERE user_id IN "
            + "(SELECT id FROM users WHERE email LIKE '"
            + EMAIL_PREFIX
            + "%')");
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%'");
  }

  @Test
  @DisplayName("조건이 없으면 ACTIVE 공간이 있는 ACTIVE 시설을 id 순으로 모두 주고, 슬롯이 없는 시설은 0/0이다")
  void listsActiveFacilitiesWithActiveSpace() {
    Long first = insertFacility("응봉공원 테니스장", "성동구");
    insertSpace(first, 1, "테니스장");
    Long noSlot = insertFacility("슬롯 없는 구장", "중구");
    insertSpace(noSlot, 1, "축구장");
    Long hidden = insertFacility("숨긴 시설", "중구", "HIDDEN");
    insertSpace(hidden, 1, "테니스장");
    Long inactiveSpaceOnly = insertFacility("공간 닫힌 시설", "중구");
    insertSpace(inactiveSpaceOnly, 1, "테니스장", "INACTIVE");
    insertFacility("공간 없는 시설", "중구");

    FacilityListResponse response = search(null, null, null, null);

    assertThat(response.count()).isEqualTo(2);
    assertThat(response.items())
        .extracting(FacilitySummaryResponse::facilityId)
        .containsExactly(first, noSlot);
    FacilitySummaryResponse empty = response.items().get(1);
    assertThat(empty.availableSlotCount()).isZero();
    assertThat(empty.waitingCount()).isZero();
    assertThat(empty.favorite()).isFalse();
  }

  @Test
  @DisplayName("항목은 시설 값과 ACTIVE 공간의 종목을 중복 없이 공간 번호 순으로 준다")
  void mapsFacilityFields() {
    Long facilityId = insertFacility("다목적 체육공원", "성동구");
    insertSpace(facilityId, 1, "풋살장");
    insertSpace(facilityId, 2, "테니스장");
    insertSpace(facilityId, 3, "풋살장");
    insertSpace(facilityId, 4, "농구장", "INACTIVE");

    FacilitySummaryResponse item = only(search(null, null, null, null));

    assertThat(item.facilityId()).isEqualTo(facilityId);
    assertThat(item.name()).isEqualTo("다목적 체육공원");
    assertThat(item.areaName()).isEqualTo("성동구");
    assertThat(item.sports()).containsExactly("풋살장", "테니스장");
    assertThat(item.lat()).isEqualTo(37.5521);
    assertThat(item.lng()).isEqualTo(127.0321);
  }

  @Test
  @DisplayName("imageUrl은 사진이 있으면 상세 응답의 imageUrl과 같은 값이고, 없으면 null이다")
  void givesSameImageUrlAsDetail() {
    Long withImage = insertFacility("사진 있는 시설", "중구");
    insertSpace(withImage, 1, "테니스장");
    jdbcTemplate.update(
        "UPDATE facility SET image_path = ? WHERE id = ?", "/images/facility/demo.jpg", withImage);
    Long withoutImage = insertFacility("사진 없는 시설", "중구");
    insertSpace(withoutImage, 1, "테니스장");

    FacilityListResponse response = search(request());

    assertThat(response.items())
        .extracting(FacilitySummaryResponse::facilityId, FacilitySummaryResponse::imageUrl)
        .containsExactly(tuple(withImage, "/images/facility/demo.jpg"), tuple(withoutImage, null));
    assertThat(response.items().get(0).imageUrl())
        .isEqualTo(facilityService.getFacility(null, withImage).imageUrl());
  }

  @Test
  @DisplayName("빈자리는 날짜를 안 주면 DB 오늘의, 아직 시작하지 않은 ACTIVE 공간의 ACTIVE 슬롯 중 남은 자리가 있는 것만 센다")
  void countsAvailableSlotsToday() {
    Long facilityId = insertFacility("테스트 시설", "중구");
    Long space = insertSpace(facilityId, 1, "테니스장");
    Long closedSpace = insertSpace(facilityId, 2, "테니스장", "INACTIVE");
    insertSlot(space, TODAY_LATER, 1, "ACTIVE");
    insertSlot(space, TODAY_EVENING, 1, "ACTIVE");
    insertSlot(space, TODAY_PAST, 1, "ACTIVE"); // 이미 시작
    insertSlot(space, "2030-06-15 16:00:00", 0, "ACTIVE"); // 마감
    insertSlot(space, "2030-06-15 20:00:00", 1, "INACTIVE"); // 운영 중단
    insertSlot(closedSpace, TODAY_LATER, 1, "ACTIVE"); // 닫힌 공간
    insertSlot(space, TOMORROW_MORNING, 1, "ACTIVE"); // 다른 날

    FacilitySummaryResponse item = only(search(null, null, null, null));

    assertThat(item.availableSlotCount()).isEqualTo(2);
    assertThat(item.waitingCount()).isZero();
  }

  @Test
  @DisplayName("날짜를 주면 그 날짜의 슬롯만 센다")
  void countsGivenDate() {
    Long facilityId = insertFacility("테스트 시설", "중구");
    Long space = insertSpace(facilityId, 1, "테니스장");
    insertSlot(space, TODAY_LATER, 1, "ACTIVE");
    insertSlot(space, TOMORROW_MORNING, 1, "ACTIVE");
    insertSlot(space, "2030-06-16 10:00:00", 1, "ACTIVE");
    Long fullTomorrow = insertSlot(space, "2030-06-16 12:00:00", 0, "ACTIVE");
    insertWaitlist(fullTomorrow, "WAITING");

    FacilitySummaryResponse tomorrow = only(search(null, null, null, TOMORROW));
    FacilitySummaryResponse yesterday = only(search(null, null, null, TODAY.minusDays(1)));

    assertThat(tomorrow.availableSlotCount()).isEqualTo(2);
    assertThat(tomorrow.waitingCount()).isEqualTo(1);
    assertThat(yesterday.availableSlotCount()).isZero();
    assertThat(yesterday.waitingCount()).isZero();
  }

  @Test
  @DisplayName(
      "대기는 같은 슬롯 조건의 WAITING·OFFERED만 합하고, 끝난 대기와 지난·다른 날 슬롯의 대기는 빼며, 빈자리 수는 대기 수에 따라 늘지 않는다")
  void sumsActiveWaitlists() {
    Long facilityId = insertFacility("테스트 시설", "중구");
    Long space = insertSpace(facilityId, 1, "테니스장");
    Long full = insertSlot(space, TODAY_LATER, 0, "ACTIVE");
    insertWaitlist(full, "WAITING");
    insertWaitlist(full, "OFFERED");
    for (String closed : List.of("ASSIGNED", "OFFER_EXPIRED", "SKIPPED_LIMIT", "CANCELLED")) {
      insertWaitlist(full, closed);
    }
    Long open = insertSlot(space, TODAY_EVENING, 1, "ACTIVE");
    insertWaitlist(open, "WAITING");
    insertWaitlist(open, "WAITING");
    Long past = insertSlot(space, TODAY_PAST, 0, "ACTIVE");
    insertWaitlist(past, "WAITING");
    Long other = insertSlot(space, TOMORROW_MORNING, 0, "ACTIVE");
    insertWaitlist(other, "WAITING");

    FacilitySummaryResponse item = only(search(null, null, null, null));

    assertThat(item.waitingCount()).isEqualTo(4);
    assertThat(item.availableSlotCount()).isEqualTo(1);
  }

  @Test
  @DisplayName("sport는 공간 종목과 정확히 일치하는 시설만 주고, 요약도 그 종목 공간만 세며, sports는 시설의 전체 종목이다")
  void filtersBySportExactly() {
    Long mixed = insertFacility("다목적 체육공원", "성동구");
    Long tennis = insertSpace(mixed, 1, "테니스장");
    Long futsal = insertSpace(mixed, 2, "풋살장");
    insertSlot(tennis, TODAY_LATER, 1, "ACTIVE");
    insertSlot(futsal, TODAY_LATER, 1, "ACTIVE");
    Long fullFutsal = insertSlot(futsal, TODAY_EVENING, 0, "ACTIVE");
    insertWaitlist(fullFutsal, "WAITING");
    Long futsalOnly = insertFacility("풋살 전용 구장", "중구");
    insertSpace(futsalOnly, 1, "풋살장");
    Long closedTennis = insertFacility("테니스 닫힌 시설", "중구");
    insertSpace(closedTennis, 1, "테니스장", "INACTIVE");
    insertSpace(closedTennis, 2, "풋살장");

    FacilityListResponse response = search(null, null, "테니스장", null);

    assertThat(response.items())
        .extracting(FacilitySummaryResponse::facilityId)
        .containsExactly(mixed);
    FacilitySummaryResponse item = response.items().get(0);
    assertThat(item.availableSlotCount()).isEqualTo(1);
    assertThat(item.waitingCount()).isZero();
    assertThat(item.sports()).containsExactly("테니스장", "풋살장");
    assertThat(search(null, null, "테니스", null).items()).isEmpty();
  }

  @Test
  @DisplayName("q는 시설 이름·자치구·ACTIVE 공간 종목 중 하나에 부분 일치하면 주고, 앞뒤 공백은 지운다")
  void matchesKeyword() {
    Long byName = insertFacility("응봉공원 테니스장", "성동구");
    insertSpace(byName, 1, "테니스장");
    Long byArea = insertFacility("살곶이 체육공원", "성동구");
    insertSpace(byArea, 1, "축구장");
    Long bySport = insertFacility("중랑천 체육공원", "중랑구");
    insertSpace(bySport, 1, "풋살장");
    insertSpace(bySport, 2, "테니스장");
    Long inactiveSport = insertFacility("닫힌 코트 공원", "중구");
    insertSpace(inactiveSport, 1, "축구장");
    insertSpace(inactiveSport, 2, "테니스장", "INACTIVE");

    assertThat(ids(search(null, " 테니스 ", null, null))).containsExactly(byName, bySport);
    assertThat(ids(search(null, "성동", null, null))).containsExactly(byName, byArea);
    assertThat(ids(search(null, "체육공원", null, null))).containsExactly(byArea, bySport);
    assertThat(ids(search(null, "없는 이름", null, null))).isEmpty();
  }

  @Test
  @DisplayName("q의 %, _, \\는 와일드카드가 아니라 글자 그대로 찾는다")
  void escapesLikeWildcards() {
    Long percent = insertFacility("100% 코트", "중구");
    insertSpace(percent, 1, "테니스장");
    Long underscore = insertFacility("A_B 구장", "중구");
    insertSpace(underscore, 1, "축구장");
    Long backslash = insertFacility("C\\D 구장", "중구");
    insertSpace(backslash, 1, "축구장");
    Long plain = insertFacility("AXB 구장", "중구");
    insertSpace(plain, 1, "축구장");

    assertThat(ids(search(null, "%", null, null))).containsExactly(percent);
    assertThat(ids(search(null, "A_B", null, null))).containsExactly(underscore);
    assertThat(ids(search(null, "_", null, null))).containsExactly(underscore);
    assertThat(ids(search(null, "\\", null, null))).containsExactly(backslash);
  }

  @Test
  @DisplayName("q의 단어마다 이름·자치구·종목 중 하나에 맞아야 하고, 자치구 약칭은 정식 이름으로 찾는다")
  void matchesEveryWordWithDistrictShortName() {
    Long gangnamTennis = insertFacility("대치 공원", "강남구");
    insertSpace(gangnamTennis, 1, "테니스장");
    Long gangnamFutsal = insertFacility("개포 공원", "강남구");
    insertSpace(gangnamFutsal, 1, "풋살장");
    Long seochoTennis = insertFacility("양재 공원", "서초구");
    insertSpace(seochoTennis, 1, "테니스장");

    assertThat(ids(search(null, "강남구 테니스", null, null))).containsExactly(gangnamTennis);
    assertThat(ids(search(null, "강남 테니스", null, null))).containsExactly(gangnamTennis);
    assertThat(ids(search(null, "테니스\u3000강남", null, null))).containsExactly(gangnamTennis);
    assertThat(ids(search(null, "강남", null, null))).containsExactly(gangnamTennis, gangnamFutsal);
    assertThat(ids(search(null, "강남 서초", null, null))).isEmpty();
  }

  @Test
  @DisplayName("약칭은 독립된 단어일 때만 자치구로 바꾸므로 다른 구의 '강서…' 이름 시설은 '강서'로 나오지 않는다")
  void shortNameMatchesDistrictOnly() {
    Long inGangseo = insertFacility("방화 공원", "강서구");
    insertSpace(inGangseo, 1, "축구장");
    Long namedGangseo = insertFacility("강서체육센터", "양천구");
    insertSpace(namedGangseo, 1, "축구장");

    assertThat(ids(search(null, "강서", null, null))).containsExactly(inGangseo);
    assertThat(ids(search(null, "강서체육센터", null, null))).containsExactly(namedGangseo);
  }

  @Test
  @DisplayName("'중' 한 글자는 약칭이 아니라 부분 일치 단어이고, 중구는 '중구'로 찾는다")
  void singleLetterJungIsNotDistrict() {
    Long jungGu = insertFacility("남산 공원", "중구");
    insertSpace(jungGu, 1, "축구장");
    Long jungnang = insertFacility("면목 공원", "중랑구");
    insertSpace(jungnang, 1, "축구장");
    Long namedJung = insertFacility("중앙 공원", "마포구");
    insertSpace(namedJung, 1, "축구장");

    assertThat(ids(search(null, "중", null, null))).containsExactly(jungGu, jungnang, namedJung);
    assertThat(ids(search(null, "중구", null, null))).containsExactly(jungGu);
  }

  @Test
  @DisplayName("공백 없는 '강남구테니스'는 나누지 않고 하나의 부분 일치 단어로 찾는다")
  void doesNotSplitWordWithoutSpace() {
    Long gangnamTennis = insertFacility("대치 공원", "강남구");
    insertSpace(gangnamTennis, 1, "테니스장");
    Long named = insertFacility("강남구테니스장", "강남구");
    insertSpace(named, 1, "테니스장");

    assertThat(ids(search(null, "강남구테니스", null, null))).containsExactly(named);
  }

  @Test
  @DisplayName("여러 단어의 %, _, \\도 단어마다 글자 그대로 찾는다")
  void escapesLikeWildcardsPerWord() {
    Long percent = insertFacility("100% 코트", "강남구");
    insertSpace(percent, 1, "테니스장");
    Long underscore = insertFacility("A_B 구장", "강남구");
    insertSpace(underscore, 1, "테니스장");
    Long backslash = insertFacility("C\\D 구장", "강남구");
    insertSpace(backslash, 1, "테니스장");
    Long plain = insertFacility("AXB 100 CD 구장", "강남구");
    insertSpace(plain, 1, "테니스장");

    assertThat(ids(search(null, "강남 %", null, null))).containsExactly(percent);
    assertThat(ids(search(null, "테니스 _", null, null))).containsExactly(underscore);
    assertThat(ids(search(null, "강남 \\", null, null))).containsExactly(backslash);
    assertThat(ids(search(null, "A_B 테니스", null, null))).containsExactly(underscore);
  }

  @Test
  @DisplayName("단어별 검색어와 sport는 AND다")
  void combinesWordsAndSport() {
    Long tennisAndFutsal = insertFacility("대치 공원", "강남구");
    insertSpace(tennisAndFutsal, 1, "테니스장");
    insertSpace(tennisAndFutsal, 2, "풋살장");
    Long tennisOnly = insertFacility("개포 공원", "강남구");
    insertSpace(tennisOnly, 1, "테니스장");
    Long futsalElsewhere = insertFacility("양재 공원", "서초구");
    insertSpace(futsalElsewhere, 1, "풋살장");

    assertThat(ids(search(null, "강남 공원", "풋살장", null))).containsExactly(tennisAndFutsal);
    assertThat(ids(search(null, "강남 테니스", "풋살장", null))).containsExactly(tennisAndFutsal);
  }

  @Test
  @DisplayName("q와 sport를 함께 주면 둘 다 맞는 시설만 주고, 빈 문자열은 조건이 없는 것과 같다")
  void combinesKeywordAndSport() {
    Long tennisInSeongdong = insertFacility("응봉공원", "성동구");
    insertSpace(tennisInSeongdong, 1, "테니스장");
    Long futsalInSeongdong = insertFacility("살곶이 공원", "성동구");
    insertSpace(futsalInSeongdong, 1, "풋살장");
    Long tennisElsewhere = insertFacility("중랑천 공원", "중랑구");
    insertSpace(tennisElsewhere, 1, "테니스장");

    assertThat(ids(search(null, "성동", "테니스장", null))).containsExactly(tennisInSeongdong);
    assertThat(ids(search(null, "  ", "", null)))
        .containsExactly(tennisInSeongdong, futsalInSeongdong, tennisElsewhere);
  }

  @Test
  @DisplayName("favorite은 본인의 ACTIVE 즐겨찾기만 true이고, 비로그인이면 모두 false다")
  void marksOwnActiveFavorite() {
    Long userId = insertUser();
    Long otherId = insertUser();
    Long mine = insertFacility("내 즐겨찾기", "중구");
    insertSpace(mine, 1, "테니스장");
    Long released = insertFacility("해제한 즐겨찾기", "중구");
    insertSpace(released, 1, "테니스장");
    Long othersOnly = insertFacility("남의 즐겨찾기", "중구");
    insertSpace(othersOnly, 1, "테니스장");
    insertFavorite(userId, mine, "ACTIVE");
    insertFavorite(otherId, mine, "ACTIVE");
    insertFavorite(userId, released, "INACTIVE");
    insertFavorite(otherId, othersOnly, "ACTIVE");

    assertThat(search(userId, null, null, null).items())
        .extracting(FacilitySummaryResponse::favorite)
        .containsExactly(true, false, false);
    assertThat(search(null, null, null, null).items())
        .extracting(FacilitySummaryResponse::favorite)
        .containsExactly(false, false, false);
  }

  @Test
  @DisplayName("favorite=true면 본인의 ACTIVE 즐겨찾기 시설만 다른 조건과 함께 주고 count도 그 수다")
  void filtersByFavorite() {
    Long userId = insertUser();
    Long otherId = insertUser();
    Long open = insertFacility("빈자리 즐겨찾기", "중구");
    insertSlot(insertSpace(open, 1, "테니스장"), TODAY_LATER, 1, "ACTIVE");
    Long full = insertFacility("마감 즐겨찾기", "중구");
    insertSlot(insertSpace(full, 1, "테니스장"), TODAY_LATER, 0, "ACTIVE");
    Long released = insertFacility("해제한 즐겨찾기", "중구");
    insertSpace(released, 1, "테니스장");
    Long othersOnly = insertFacility("남의 즐겨찾기", "중구");
    insertSpace(othersOnly, 1, "테니스장");
    Long hidden = insertFacility("숨긴 즐겨찾기", "중구", "HIDDEN");
    insertSpace(hidden, 1, "테니스장");
    insertFavorite(userId, open, "ACTIVE");
    insertFavorite(userId, full, "ACTIVE");
    insertFavorite(userId, released, "INACTIVE");
    insertFavorite(userId, hidden, "ACTIVE");
    insertFavorite(otherId, othersOnly, "ACTIVE");

    FacilityListResponse favorites = search(userId, request().favorite());

    assertThat(favorites.count()).isEqualTo(2);
    assertThat(ids(favorites)).containsExactly(open, full);
    assertThat(favorites.items())
        .extracting(FacilitySummaryResponse::favorite)
        .containsExactly(true, true);
    assertThat(ids(search(userId, request().favorite().available()))).containsExactly(open);
  }

  @Test
  @DisplayName("로그인 없이 favorite=true면 401 UNAUTHORIZED이고, favorite=false면 200이다")
  void requiresLoginForFavoriteFilter() throws Exception {
    mockMvc
        .perform(get("/api/facilities").param("favorite", "true"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    mockMvc.perform(get("/api/facilities").param("favorite", "false")).andExpect(status().isOk());
  }

  @Test
  @DisplayName("로그인 없이 GET /api/facilities를 부르면 200과 명세의 필드 11개를 준다")
  void allowsAnonymousRequest() throws Exception {
    Long facilityId = insertFacility("응봉공원 테니스장", "성동구");
    insertSpace(facilityId, 1, "테니스장");

    mockMvc
        .perform(get("/api/facilities").param("sport", "테니스장"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.code").value("OK"))
        .andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.items.length()").value(1))
        .andExpect(jsonPath("$.data.items[0].length()").value(11))
        .andExpect(jsonPath("$.data.items[0].facilityId").value(facilityId))
        .andExpect(jsonPath("$.data.items[0].sports[0]").value("테니스장"))
        .andExpect(jsonPath("$.data.items[0].lat").value(37.5521))
        .andExpect(jsonPath("$.data.items[0].distanceKm").isNumber())
        .andExpect(jsonPath("$.data.items[0].favorite").value(false));
  }

  @Test
  @DisplayName("로그인 세션으로 부르면 본인 즐겨찾기 시설의 favorite이 true다")
  void usesSessionUser() throws Exception {
    Long facilityId = insertFacility("응봉공원 테니스장", "성동구");
    insertSpace(facilityId, 1, "테니스장");
    Cookie session = signUp(EMAIL_PREFIX + "session@example.com");
    Long userId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM users WHERE email = ?",
            Long.class,
            EMAIL_PREFIX + "session@example.com");
    insertFavorite(userId, facilityId, "ACTIVE");

    mockMvc
        .perform(get("/api/facilities").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.items[0].favorite").value(true));
  }

  @Test
  @DisplayName("시간대를 주면 시작 시각이 timeFrom 이상 timeTo 미만인 슬롯만 세고, 24:00까지 줄 수 있다")
  void countsSlotsInTimeRange() {
    Long facilityId = insertFacility("테스트 시설", "중구");
    Long space = insertSpace(facilityId, 1, "테니스장");
    insertSlot(space, "2030-06-16 18:59:00", 1, "ACTIVE");
    insertSlot(space, "2030-06-16 19:00:00", 1, "ACTIVE");
    insertSlot(space, "2030-06-16 21:59:00", 1, "ACTIVE");
    insertSlot(space, "2030-06-16 22:00:00", 1, "ACTIVE");
    insertSlot(space, "2030-06-16 23:59:00", 1, "ACTIVE");
    insertSlot(space, "2030-06-17 00:00:00", 1, "ACTIVE"); // 다른 날

    assertThat(availableInRange("19:00", "22:00")).isEqualTo(2);
    assertThat(availableInRange("19:00", "24:00")).isEqualTo(4);
    assertThat(availableInRange("22:00", null)).isEqualTo(2);
    assertThat(availableInRange(null, "19:00")).isEqualTo(1);
    assertThat(availableInRange("00:00", "24:00")).isEqualTo(5);
    assertThat(availableInRange("", " ")).isEqualTo(5);
  }

  @Test
  @DisplayName("시간대를 주면 대기 수도 그 시간대 슬롯만 합하고, available이 없으면 시설은 거르지 않는다")
  void appliesTimeRangeToWaitingCount() {
    Long facilityId = insertFacility("테스트 시설", "중구");
    Long space = insertSpace(facilityId, 1, "테니스장");
    Long afternoon = insertSlot(space, TODAY_LATER, 0, "ACTIVE");
    insertWaitlist(afternoon, "WAITING");
    Long evening = insertSlot(space, TODAY_EVENING, 0, "ACTIVE");
    insertWaitlist(evening, "WAITING");
    insertWaitlist(evening, "OFFERED");

    FacilitySummaryResponse inRange = only(search(request().time("18:00", "20:00")));
    FacilitySummaryResponse outOfRange = only(search(request().time("20:00", "24:00")));

    assertThat(inRange.waitingCount()).isEqualTo(2);
    assertThat(outOfRange.waitingCount()).isZero();
    assertThat(outOfRange.availableSlotCount()).isZero();
  }

  @Test
  @DisplayName("available=true면 고른 날짜·시간대·종목에 예약 가능한 슬롯이 있는 시설만 주고, q와도 함께 적용한다")
  void combinesAvailableWithOtherFilters() {
    Long evening = insertFacility("저녁 구장", "성동구");
    Long eveningSpace = insertSpace(evening, 1, "테니스장");
    insertSlot(eveningSpace, TODAY_EVENING, 1, "ACTIVE");
    Long afternoon = insertFacility("오후 구장", "성동구");
    insertSlot(insertSpace(afternoon, 1, "테니스장"), TODAY_LATER, 1, "ACTIVE");
    Long full = insertFacility("마감 구장", "성동구");
    insertSlot(insertSpace(full, 1, "테니스장"), TODAY_EVENING, 0, "ACTIVE");
    Long futsal = insertFacility("풋살만 빈 구장", "성동구");
    insertSlot(insertSpace(futsal, 1, "테니스장"), TODAY_EVENING, 0, "ACTIVE");
    insertSlot(insertSpace(futsal, 2, "풋살장"), TODAY_EVENING, 1, "ACTIVE");
    Long otherArea = insertFacility("중랑 구장", "중랑구");
    insertSlot(insertSpace(otherArea, 1, "테니스장"), TODAY_EVENING, 1, "ACTIVE");
    Long noSlot = insertFacility("슬롯 없는 구장", "성동구");
    insertSpace(noSlot, 1, "테니스장");

    assertThat(ids(search(request().available())))
        .containsExactly(evening, afternoon, futsal, otherArea);
    assertThat(
            ids(
                search(
                    request()
                        .q("성동")
                        .sport("테니스장")
                        .date(TODAY)
                        .available()
                        .time("18:00", "24:00")
                        .radiusKm(10.0))))
        .containsExactly(evening);
    assertThat(ids(search(request().date(TOMORROW).available()))).isEmpty();
  }

  @Test
  @DisplayName("좌표를 안 주면 기본 좌표, 주면 그 좌표에서 가까운 순으로 주고, 거리가 같으면 id 순이며 distanceKm는 소수 1자리다")
  void sortsByDistance() {
    Long far = insertFacilityAt("먼 구장", 37.6000, 127.1000);
    Long near = insertFacilityAt("가까운 구장", DEFAULT_LAT, DEFAULT_LNG);
    Long middle = insertFacilityAt("중간 구장", 37.5521, 127.0321);
    Long sameAsMiddle = insertFacilityAt("같은 위치 구장", 37.5521, 127.0321);

    FacilityListResponse byDefault = search(request());
    FacilityListResponse byGiven = search(request().location(37.6000, 127.1000).sort("distance"));

    assertThat(ids(byDefault)).containsExactly(near, middle, sameAsMiddle, far);
    assertThat(byDefault.items().get(0).distanceKm()).isZero();
    assertThat(byDefault.items().get(1).distanceKm())
        .isEqualTo(roundedKm(meters(middle, DEFAULT_LAT, DEFAULT_LNG)));
    assertThat(ids(byGiven)).containsExactly(far, middle, sameAsMiddle, near);
    assertThat(byGiven.items().get(0).distanceKm()).isZero();
    assertThat(byGiven.items().get(3).distanceKm())
        .isEqualTo(roundedKm(meters(near, 37.6000, 127.1000)));
  }

  @Test
  @DisplayName("radiusKm는 반올림하기 전 거리로 거르고, 좌표가 없으면 기본 좌표 기준이다")
  void filtersByRadius() {
    // 기본 좌표에서 위도로 0.0094도(약 1.045km). distanceKm는 1.0으로 반올림된다
    Long facility = insertFacilityAt("경계 구장", DEFAULT_LAT + 0.0094, DEFAULT_LNG);
    double km = meters(facility, DEFAULT_LAT, DEFAULT_LNG) / 1000;
    assertThat(km).isBetween(1.0001, 1.0499);

    assertThat(ids(search(request().radiusKm(1.0)))).isEmpty();
    assertThat(ids(search(request().radiusKm(km - 0.000001)))).isEmpty();
    assertThat(ids(search(request().radiusKm(km + 0.000001)))).containsExactly(facility);
    assertThat(only(search(request().radiusKm(2.0))).distanceKm()).isEqualTo(1.0);
    assertThat(ids(search(request().location(37.7, 127.2).radiusKm(2.0)))).isEmpty();
  }

  @Test
  @DisplayName("좌표·반경·정렬·시간 값이 잘못되면 400 INVALID_INPUT이고 fields에 파라미터 이름을 준다")
  void rejectsInvalidInput() {
    assertInvalid(request().location(37.5, null), "lng");
    assertInvalid(request().location(null, 127.0), "lat");
    assertInvalid(request().location(90.1, 127.0), "lat");
    assertInvalid(request().location(Double.NaN, 127.0), "lat");
    assertInvalid(request().location(37.5, 180.1), "lng");
    assertInvalid(request().location(37.5, -180.0), "lng");
    assertInvalid(request().location(37.5, Double.POSITIVE_INFINITY), "lng");
    assertInvalid(request().radiusKm(0.0), "radiusKm");
    assertInvalid(request().radiusKm(-1.0), "radiusKm");
    assertInvalid(request().radiusKm(Double.NaN), "radiusKm");
    assertInvalid(request().radiusKm(Double.POSITIVE_INFINITY), "radiusKm");
    assertInvalid(request().sort("name"), "sort");
    assertInvalid(request().time("9:00", null), "timeFrom");
    assertInvalid(request().time("24:00", null), "timeFrom");
    assertInvalid(request().time(null, "24:01"), "timeTo");
    assertInvalid(request().time(null, "19:60"), "timeTo");
    assertInvalid(request().time("19:00", "19:00"), "timeTo");
    assertInvalid(request().time("22:00", "02:00"), "timeTo");
    assertInvalid(request().location(91.0, 181.0).sort("x"), "lat", "lng", "sort");
  }

  @Test
  @DisplayName("GET /api/facilities에 필터를 함께 주면 조건에 맞는 시설만 거리와 함께 준다")
  void appliesFiltersOverHttp() throws Exception {
    Long facilityId = insertFacilityAt("응봉공원 테니스장", 37.5521, 127.0321);
    Long other = insertFacilityAt("먼 구장", 37.7000, 127.2000);
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining) "
            + "SELECT id, CURDATE() + INTERVAL 1 DAY + INTERVAL 19 HOUR, "
            + "CURDATE() + INTERVAL 1 DAY + INTERVAL 21 HOUR, 6000, 1, 1 "
            + "FROM space WHERE facility_id IN (?, ?)",
        facilityId,
        other);
    String date =
        jdbcTemplate
            .queryForObject("SELECT CURDATE() + INTERVAL 1 DAY", LocalDate.class)
            .toString();

    mockMvc
        .perform(
            get("/api/facilities")
                .param("date", date)
                .param("available", "true")
                .param("timeFrom", "19:00")
                .param("timeTo", "24:00")
                .param("lat", "37.5521")
                .param("lng", "127.0321")
                .param("radiusKm", "2")
                .param("sort", "distance"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.count").value(1))
        .andExpect(jsonPath("$.data.items[0].facilityId").value(facilityId))
        .andExpect(jsonPath("$.data.items[0].distanceKm").value(0.0))
        .andExpect(jsonPath("$.data.items[0].availableSlotCount").value(1));
    mockMvc
        .perform(get("/api/facilities").param("timeFrom", "19"))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("INVALID_INPUT"))
        .andExpect(jsonPath("$.data.fields[0].field").value("timeFrom"));
  }

  private int availableInRange(String timeFrom, String timeTo) {
    return only(search(request().date(TOMORROW).time(timeFrom, timeTo))).availableSlotCount();
  }

  private void assertInvalid(Request request, String... fields) {
    BusinessException exception =
        catchThrowableOfType(BusinessException.class, () -> search(request));
    assertThat(exception).isNotNull();
    assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT);
    assertThat(((InvalidInputData) exception.getData()).fields())
        .extracting(InvalidInputData.FieldMessage::field)
        .containsExactly(fields);
  }

  private double meters(Long facilityId, double lat, double lng) {
    return jdbcTemplate.queryForObject(
        "SELECT ST_Distance_Sphere(POINT(lng, lat), POINT(?, ?)) FROM facility WHERE id = ?",
        Double.class,
        lng,
        lat,
        facilityId);
  }

  private static double roundedKm(double meters) {
    return Math.round(meters / 100) / 10.0;
  }

  /** 테니스장 공간 하나를 가진 ACTIVE 시설. */
  private Long insertFacilityAt(String name, double lat, double lng) {
    Long facilityId = insertFacility(name, "중구");
    jdbcTemplate.update("UPDATE facility SET lat = ?, lng = ? WHERE id = ?", lat, lng, facilityId);
    insertSpace(facilityId, 1, "테니스장");
    return facilityId;
  }

  private FacilityListResponse search(Long userId, String q, String sport, LocalDate date) {
    return search(userId, request().q(q).sport(sport).date(date));
  }

  private FacilityListResponse search(Request request) {
    return search(null, request);
  }

  /**
   * DB 시각을 {@link #DB_NOW}로 고정하고 검색한다.
   *
   * <p>SET timestamp는 그 연결에만 적용되므로 트랜잭션으로 묶어 서비스가 같은 연결을 쓰게 한다. 연결은 풀로 돌아가므로 실패해도 되돌린다.
   */
  private FacilityListResponse search(Long userId, Request request) {
    return transactionTemplate.execute(
        status -> {
          try {
            jdbcTemplate.update("SET timestamp = UNIX_TIMESTAMP(?)", DB_NOW);
            assertThat(isDbTime()).as("DB 시각 고정").isTrue();
            FacilityListResponse response = facilityService.search(userId, request.build());
            assertThat(isDbTime()).as("조회 뒤에도 같은 연결").isTrue();
            return response;
          } finally {
            jdbcTemplate.update("SET timestamp = DEFAULT");
          }
        });
  }

  private boolean isDbTime() {
    return jdbcTemplate.queryForObject(
        "SELECT NOW(6) = CAST(? AS DATETIME(6))", Boolean.class, DB_NOW);
  }

  private static FacilitySummaryResponse only(FacilityListResponse response) {
    assertThat(response.items()).hasSize(1);
    return response.items().get(0);
  }

  private static List<Long> ids(FacilityListResponse response) {
    return response.items().stream().map(FacilitySummaryResponse::facilityId).toList();
  }

  private Cookie signUp(String email) throws Exception {
    Cookie token =
        mockMvc.perform(get("/api/time")).andReturn().getResponse().getCookie("XSRF-TOKEN");
    assertThat(token).isNotNull();
    Cookie session =
        mockMvc
            .perform(
                post("/api/auth/signup")
                    .cookie(token)
                    .header("X-XSRF-TOKEN", token.getValue())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        "{\"email\":\""
                            + email
                            + "\",\"password\":\"Password123!\","
                            + "\"passwordConfirm\":\"Password123!\",\"name\":\"김민수\","
                            + "\"termsAgreed\":true,\"notifyOptIn\":false}"))
            .andExpect(status().isCreated())
            .andReturn()
            .getResponse()
            .getCookie("SESSION");
    assertThat(session).isNotNull();
    return session;
  }

  private Long insertFacility(String name, String areaName) {
    return insertFacility(name, areaName, "ACTIVE");
  }

  private Long insertFacility(String name, String areaName, String status) {
    jdbcTemplate.update(
        "INSERT INTO facility (source_key, name, area_name, lat, lng, pay_type, source_updated_at, status) "
            + "VALUES (?, ?, ?, 37.5521, 127.0321, 'PAID', '2026-12-01', ?)",
        "search-test-" + (++sequence),
        name,
        areaName,
        status);
    return lastId("facility");
  }

  private Long insertSpace(Long facilityId, int spaceNo, String sport) {
    return insertSpace(facilityId, spaceNo, sport, "ACTIVE");
  }

  private Long insertSpace(Long facilityId, int spaceNo, String sport, String status) {
    jdbcTemplate.update(
        "INSERT INTO space (facility_id, name, space_no, sport, weekday_svc_id, status) "
            + "VALUES (?, ?, ?, ?, ?, ?)",
        facilityId,
        sport + spaceNo,
        spaceNo,
        sport,
        "SEARCH-TEST-" + (++sequence),
        status);
    return lastId("space");
  }

  /** 정원 1, 이용 시간 2시간. remaining이 0이면 마감이다. */
  private Long insertSlot(Long spaceId, String startAt, int remaining, String status) {
    jdbcTemplate.update(
        "INSERT INTO slot (space_id, start_at, end_at, price, capacity, remaining, status) "
            + "VALUES (?, ?, CAST(? AS DATETIME(6)) + INTERVAL 2 HOUR, 6000, 1, ?, ?)",
        spaceId,
        startAt,
        startAt,
        remaining,
        status);
    return lastId("slot");
  }

  /** 같은 슬롯 활성 대기는 사람마다 1건이라 대기마다 새 사용자를 만든다. */
  private void insertWaitlist(Long slotId, String status) {
    jdbcTemplate.update(
        "INSERT INTO waitlist (user_id, slot_id, status) VALUES (?, ?, ?)",
        insertUser(),
        slotId,
        status);
  }

  private void insertFavorite(Long userId, Long facilityId, String status) {
    jdbcTemplate.update(
        "INSERT INTO favorite (user_id, facility_id, status) VALUES (?, ?, ?)",
        userId,
        facilityId,
        status);
  }

  private Long insertUser() {
    jdbcTemplate.update(
        "INSERT INTO users (email, password_hash, name, terms_agreed_at) "
            + "VALUES (?, 'hash', '사용자', NOW(6))",
        EMAIL_PREFIX + (++sequence) + "@example.com");
    return lastId("users");
  }

  private Long lastId(String table) {
    return jdbcTemplate.queryForObject("SELECT MAX(id) FROM " + table, Long.class);
  }

  private static Request request() {
    return new Request();
  }

  /** 필요한 파라미터만 채워 SearchFacilitiesRequest를 만든다. */
  private static final class Request {
    private String q;
    private String sport;
    private LocalDate date;
    private boolean available;
    private String timeFrom;
    private String timeTo;
    private Double lat;
    private Double lng;
    private Double radiusKm;
    private String sort;
    private boolean favorite;

    Request favorite() {
      favorite = true;
      return this;
    }

    Request q(String value) {
      q = value;
      return this;
    }

    Request sport(String value) {
      sport = value;
      return this;
    }

    Request date(LocalDate value) {
      date = value;
      return this;
    }

    Request available() {
      available = true;
      return this;
    }

    Request time(String from, String to) {
      timeFrom = from;
      timeTo = to;
      return this;
    }

    Request location(Double latitude, Double longitude) {
      lat = latitude;
      lng = longitude;
      return this;
    }

    Request radiusKm(Double value) {
      radiusKm = value;
      return this;
    }

    Request sort(String value) {
      sort = value;
      return this;
    }

    SearchFacilitiesRequest build() {
      return new SearchFacilitiesRequest(
          q, sport, date, available, timeFrom, timeTo, lat, lng, radiusKm, sort, favorite);
    }
  }
}
