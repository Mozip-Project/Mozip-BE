package com.mozip.domain.discord.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.mozip.domain.discord.config.DiscordProperties;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.service.OrganizationReviewRequestedEvent;
import com.mozip.domain.posting.entity.ReportReason;
import com.mozip.domain.posting.service.PostingReportedEvent;

class DiscordNotificationChannelTest {

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {" "})
	@DisplayName("신고 채널이 없으면 기존 심사 채널이 있어도 신고를 보내지 않는다")
	void skipsReportWithoutItsChannel(String channel) {
		DiscordClient client = mock(DiscordClient.class);
		new PostingReportListener(client, properties("review-channel", channel))
			.onPostingReported(new PostingReportedEvent(1L, 2L, "공고", 3L, "단체", 4L, ReportReason.ETC, null,
				LocalDateTime.now()));
		verifyNoInteractions(client);
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = {" "})
	@DisplayName("신고 채널만 설정된 환경에서는 단체 심사 메시지를 보내지 않는다")
	void skipsReviewWithoutItsChannel(String channel) {
		DiscordClient client = mock(DiscordClient.class);
		new OrganizationReviewRequestListener(client, properties(channel, "report-channel"))
			.onReviewRequested(new OrganizationReviewRequestedEvent(1L, "단체", OrganizationType.CLUB, null,
				OrganizationScope.UNION, null, 2L, "대표", "test@example.com", null, null, null, null));
		verifyNoInteractions(client);
	}

	private static DiscordProperties properties(String reviewChannel, String reportChannel) {
		return new DiscordProperties(true, "token", null, reviewChannel, reportChannel, List.of(), List.of(),
			"https://discord.test", "dev");
	}

}
