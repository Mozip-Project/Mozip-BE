package com.mozip.domain.discord.service;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import com.mozip.domain.posting.entity.ReportReason;
import com.mozip.domain.posting.service.PostingReportedEvent;

public final class DiscordReportMessages {

	private static final int FIELD_VALUE_LIMIT = 1024;
	private static final DateTimeFormatter REPORTED_AT_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

	private DiscordReportMessages() {
	}

	public static Map<String, Object> reportReceived(PostingReportedEvent event, String prefix) {
		List<Map<String, Object>> fields = List.of(
			field("공고 ID", event.postingId().toString(), true),
			field("공고 제목", event.postingTitle(), false),
			field("단체 ID", event.organizationId().toString(), true),
			field("단체 이름", event.organizationName(), false),
			field("신고자 회원 ID", event.reporterUserId().toString(), true),
			field("신고 사유", reasonLabel(event.reason()), false),
			field("상세 내용", event.detail(), false),
			field("접수 시각 (서버 시간)", event.reportedAt().format(REPORTED_AT_FORMAT), false));
		return Map.of(
			"content", "**" + prefix + "공고 신고 접수**",
			"embeds", List.of(Map.of("title", "신고 ID " + event.reportId(), "fields", fields)),
			"allowed_mentions", Map.of("parse", List.of()));
	}

	private static String reasonLabel(ReportReason reason) {
		return switch (reason) {
			case FALSE_INFO -> "허위 정보";
			case INAPPROPRIATE -> "부적절한 내용";
			case EXCESSIVE_PERSONAL_INFO -> "과도한 개인정보 요구";
			case ETC -> "기타";
		};
	}

	// embed 필드의 빈 값과 길이 초과는 Discord가 거부하므로, 원본은 DB에 두고 알림만 줄임
	private static Map<String, Object> field(String name, String value, boolean inline) {
		String text = value == null || value.isBlank() ? "없음" : value;
		if (text.length() > FIELD_VALUE_LIMIT) {
			int end = FIELD_VALUE_LIMIT - 1;
			if (Character.isHighSurrogate(text.charAt(end - 1))) {
				end--;
			}
			text = text.substring(0, end) + "…";
		}
		return Map.of("name", name, "value", text, "inline", inline);
	}

}
