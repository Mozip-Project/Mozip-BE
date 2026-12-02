package com.mozip.domain.discord.service;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.StringUtils;

import com.mozip.domain.discord.config.DiscordProperties;
import com.mozip.domain.posting.service.PostingReportedEvent;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
public class PostingReportListener {

	private final DiscordClient discordClient;
	private final DiscordProperties properties;

	// 롤백된 신고는 보내지 않고, 발송 실패가 이미 접수된 신고의 응답에 영향을 주지 않게 함
	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onPostingReported(PostingReportedEvent event) {
		if (!StringUtils.hasText(properties.reportChannelId())) {
			log.info("신고 채널 미설정으로 디스코드 발송 생략: reportId={}", event.reportId());
			return;
		}
		try {
			discordClient.createMessage(properties.reportChannelId(),
				DiscordReportMessages.reportReceived(event, properties.messagePrefix()));
		} catch (RuntimeException e) {
			log.error("공고 신고 디스코드 발송 실패: reportId={}, postingId={}", event.reportId(), event.postingId(), e);
		}
	}

}
