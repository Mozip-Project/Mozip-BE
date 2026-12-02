package com.mozip.domain.discord.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.mozip.domain.posting.entity.ReportReason;
import com.mozip.domain.posting.service.PostingReportedEvent;

class DiscordReportMessagesTest {

	@ParameterizedTest
	@CsvSource({"FALSE_INFO,허위 정보", "INAPPROPRIATE,부적절한 내용", "EXCESSIVE_PERSONAL_INFO,과도한 개인정보 요구", "ETC,기타"})
	@DisplayName("모든 신고 사유를 한국어로 표시한다")
	void displaysReason(ReportReason reason, String expected) {
		assertThat(fieldValue(message(reason, "내용"), "신고 사유")).isEqualTo(expected);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {"   "})
	@DisplayName("상세 내용이 없거나 공백이면 빈 필드 대신 없음을 표시한다")
	void acceptsEmptyDetail(String detail) {
		assertThat(fieldValue(message(ReportReason.ETC, detail), "상세 내용")).isEqualTo("없음");
	}

	@Test
	@DisplayName("긴 문자열은 Discord 필드 제한 안으로 자르고 이모지의 서로게이트 쌍을 분리하지 않는다")
	void truncatesLongTextWithoutSplittingEmoji() {
		String truncated = fieldValue(message(ReportReason.ETC, "가".repeat(1022) + "😀" + "나".repeat(20)), "상세 내용");
		assertThat(truncated).isEqualTo("가".repeat(1022) + "…");
		assertThat(truncated.length()).isLessThanOrEqualTo(1024);
		assertThat(fieldValue(message(ReportReason.ETC, "가".repeat(1024)), "상세 내용")).hasSize(1024).doesNotEndWith("…");
	}

	@Test
	@DisplayName("신고 내용에 멘션이 있어도 실제 멘션을 허용하지 않는다")
	void disablesMentions() {
		Map<String, Object> payload = message(ReportReason.ETC, "@everyone <@123> <@&456>");
		assertThat(payload.get("allowed_mentions")).isEqualTo(Map.of("parse", List.of()));
		assertThat(payload.get("content")).isEqualTo("**[PROD] 공고 신고 접수**");
	}

	private static Map<String, Object> message(ReportReason reason, String detail) {
		return DiscordReportMessages.reportReceived(new PostingReportedEvent(1L, 2L, "공고", 3L, "단체", 4L,
			reason, detail, LocalDateTime.of(2026, 12, 2, 12, 0)), "[PROD] ");
	}

	@SuppressWarnings("unchecked")
	private static String fieldValue(Map<String, Object> payload, String name) {
		Map<String, Object> embed = ((List<Map<String, Object>>)payload.get("embeds")).getFirst();
		return ((List<Map<String, Object>>)embed.get("fields")).stream()
			.filter(field -> name.equals(field.get("name"))).map(field -> (String)field.get("value"))
			.findFirst().orElseThrow();
	}

}
