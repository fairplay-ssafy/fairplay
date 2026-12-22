package com.fairplay.facility;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fairplay.facility.dto.RuleAnswerResponse;
import com.fairplay.global.error.BusinessException;
import com.fairplay.global.error.ErrorCode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RuleServiceTest {

  private static final String NOTICE = "주차장은 2시간까지 무료입니다.\n우천 시 이용료의 50%를 환불합니다. 평일 요금 6,000원";
  private static final String POLICY =
      "위 내용은 시설 안내문 기준이에요. 이 앱의 모의 예약에는 이용 시작 1시간 전까지 취소할 수 있고, 유료 예약은 전액 환불(모의)되는 정책이 적용돼요.";

  private final RuleFacilityReader reader = mock(RuleFacilityReader.class);
  private final LlmClient llmClient = mock(LlmClient.class);
  private final RuleService service =
      new RuleService(reader, llmClient, new QuoteVerifier(), 20_000, 60);

  @Test
  @DisplayName("없는 시설이면 NOT_FOUND이고 LLM을 부르지 않는다")
  void unknownFacility() {
    given(reader.find(1L)).willReturn(Optional.empty());

    assertThatThrownBy(() -> service.ask(1L, "주차돼요?"))
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    verifyNoInteractions(llmClient);
  }

  @Test
  @DisplayName("안내문이 없으면 LLM 없이 answered false와 전화번호를 준다")
  void noNotice() {
    for (String notice : new String[] {null, "  "}) {
      facility(notice);

      assertThat(service.ask(1L, "주차돼요?"))
          .isEqualTo(new RuleAnswerResponse.Unanswered("02-000-0000"));
    }
    verifyNoInteractions(llmClient);
  }

  @Test
  @DisplayName("확인된 인용이 있으면 확인된 것만 근거로 답한다")
  void answered() {
    facility(NOTICE);
    llm("2시간까지 무료예요.", "주차장은 2시간까지 무료입니다.", "지어낸 문장은 원문에 없습니다.");

    assertThat(service.ask(1L, "주차돼요?"))
        .isEqualTo(
            new RuleAnswerResponse.Answered(
                "2시간까지 무료예요.", List.of(new RuleAnswerResponse.Source("제목", "주차장은 2시간까지 무료입니다."))));
  }

  @Test
  @DisplayName("확인된 인용이 없거나 answer가 null이면 answered false다")
  void noVerifiedQuote() {
    facility(NOTICE);
    llm("무료예요.", "지어낸 문장은 원문에 없습니다.");
    assertThat(service.ask(1L, "주차돼요?")).isInstanceOf(RuleAnswerResponse.Unanswered.class);

    llm(null, "주차장은 2시간까지 무료입니다.");
    assertThat(service.ask(1L, "주차돼요?")).isInstanceOf(RuleAnswerResponse.Unanswered.class);
  }

  @Test
  @DisplayName("답의 금액이 인용에 없으면 answered false다")
  void unquotedAmount() {
    facility(NOTICE);
    llm("평일 요금은 7,000원이에요.", "평일 요금 6,000원");

    assertThat(service.ask(1L, "요금은?")).isInstanceOf(RuleAnswerResponse.Unanswered.class);
  }

  @Test
  @DisplayName("질문에 환불이 있으면 앱 정책 문구를 답 끝에 붙인다")
  void appendsPolicyByQuestion() {
    facility(NOTICE);
    llm("평일 요금은 6000원이에요.", "평일 요금 6,000원");

    assertThat(answerOf(service.ask(1L, "환불돼요?"))).isEqualTo("평일 요금은 6000원이에요. " + POLICY);
  }

  @Test
  @DisplayName("확인된 인용에 환불이 있으면 앱 정책 문구를 붙인다")
  void appendsPolicyByQuote() {
    facility(NOTICE);
    llm("50%를 돌려받아요.", "우천 시 이용료의 50%를 환불합니다.");

    assertThat(answerOf(service.ask(1L, "비 오면요?"))).endsWith(POLICY);
  }

  @Test
  @DisplayName("안내문은 설정한 길이까지만 LLM에 보내고, 잘린 뒤쪽 인용은 인정하지 않는다")
  void truncatesNotice() {
    RuleService shortService = new RuleService(reader, llmClient, new QuoteVerifier(), 18, 60);
    facility(NOTICE);
    llm("50%예요.", "우천 시 이용료의 50%를 환불합니다.");

    assertThat(shortService.ask(1L, "비 오면요?")).isInstanceOf(RuleAnswerResponse.Unanswered.class);
    verify(llmClient).ask(eq(NOTICE.substring(0, 18)), anyString());
  }

  @Test
  @DisplayName("노쇼 질문은 인용에 노쇼를 말하는 문장이 없으면 answered false다")
  void noShowNotQuoted() {
    facility("예약자가 현장에 없으면 즉시 퇴장 조치됩니다.");
    llm("퇴장돼요.", "예약자가 현장에 없으면 즉시 퇴장 조치됩니다.");

    assertThat(service.ask(1L, "노쇼하면 어떻게 돼요?")).isInstanceOf(RuleAnswerResponse.Unanswered.class);
  }

  @Test
  @DisplayName("노쇼 질문은 인용이 노쇼를 말하면 답한다")
  void noShowQuoted() {
    facility("무단 미이용 3회는 1개월 이용 정지입니다.");
    llm("1개월 정지돼요.", "무단 미이용 3회는 1개월 이용 정지입니다.");

    assertThat(service.ask(1L, "노쇼하면 어떻게 돼요?")).isInstanceOf(RuleAnswerResponse.Answered.class);
  }

  @Test
  @DisplayName("직권취소만 있는 인용에는 앱 정책 문구를 붙이지 않는다")
  void forcedCancelDoesNotAppendPolicy() {
    facility("부정 사용이 적발되면 직권취소 됩니다.");
    llm("양도할 수 없어요.", "부정 사용이 적발되면 직권취소 됩니다.");

    assertThat(answerOf(service.ask(1L, "양도돼요?"))).isEqualTo("양도할 수 없어요.");
  }

  @Test
  @DisplayName("전화번호는 첫 번호 하나만 내리고, 번호가 아니면 null이다")
  void phoneFormat() {
    String[][] cases = {
      {"02-300-5576, 02-304-3216", "02-300-5576"},
      {"***, ***", null},
      {null, null}
    };
    for (String[] c : cases) {
      given(reader.find(1L)).willReturn(Optional.of(new RuleFacilityReader.Row(c[0], null)));

      assertThat(service.ask(1L, "주차돼요?")).isEqualTo(new RuleAnswerResponse.Unanswered(c[1]));
    }
  }

  private void facility(String notice) {
    given(reader.find(1L))
        .willReturn(Optional.of(new RuleFacilityReader.Row("02-000-0000", notice)));
  }

  private void llm(String answer, String... excerpts) {
    List<LlmClient.Quote> quotes =
        List.of(excerpts).stream().map(e -> new LlmClient.Quote("제목", e)).toList();
    given(llmClient.ask(any(), any())).willReturn(new LlmClient.Answer(answer, quotes));
  }

  private static String answerOf(RuleAnswerResponse response) {
    return ((RuleAnswerResponse.Answered) response).answer();
  }
}
