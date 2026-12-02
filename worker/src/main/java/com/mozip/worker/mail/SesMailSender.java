package com.mozip.worker.mail;

import java.util.concurrent.TimeUnit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.mozip.domain.mail.exception.MailErrorCode;
import com.mozip.global.exception.BusinessException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.model.Body;
import software.amazon.awssdk.services.sesv2.model.Content;
import software.amazon.awssdk.services.sesv2.model.Destination;
import software.amazon.awssdk.services.sesv2.model.EmailContent;
import software.amazon.awssdk.services.sesv2.model.Message;
import software.amazon.awssdk.services.sesv2.model.SendEmailRequest;
import software.amazon.awssdk.services.sesv2.model.TooManyRequestsException;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "mail.provider", havingValue = "ses")
public class SesMailSender implements MailSender {

	private static final String CHARSET = "UTF-8";

	private final SesV2Client sesV2Client;
	private final SesProperties sesProperties;

	private final Object rateLock = new Object();
	private long nextAllowedSendAtNanos = 0L;

	@Override
	public void send(String to, String subject, String body) {
		throttle();
		SendEmailRequest request = SendEmailRequest.builder()
			.fromEmailAddress(fromAddress())
			.destination(Destination.builder().toAddresses(to).build())
			.content(EmailContent.builder()
				.simple(Message.builder()
					.subject(content(subject))
					.body(Body.builder().text(content(body)).build())
					.build())
				.build())
			.build();
		try {
			sesV2Client.sendEmail(request);
		} catch (TooManyRequestsException e) {
			throw new RetryableMailException(e);
		} catch (SdkException e) {
			log.error("SES 메일 발송 실패: cause={}", e.getClass().getSimpleName());
			throw new BusinessException(MailErrorCode.SEND_FAILED).addContext("cause", e.getClass().getSimpleName());
		}
	}

	// 지원자 수백 명에게 한 번에 보낼 때 SES 계정의 초당 발송 한도를 넘지 않도록 호출 간격을 벌림.
	// worker가 스트림을 한 건씩 순서대로 처리해서 이 지연이 곧 전체 발송 속도가 됨
	private void throttle() {
		long intervalNanos = TimeUnit.SECONDS.toNanos(1) / sesProperties.maxSendsPerSecond();
		synchronized (rateLock) {
			long now = System.nanoTime();
			long waitNanos = nextAllowedSendAtNanos - now;
			if (waitNanos > 0) {
				try {
					TimeUnit.NANOSECONDS.sleep(waitNanos);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			nextAllowedSendAtNanos = Math.max(now, nextAllowedSendAtNanos) + intervalNanos;
		}
	}

	private static Content content(String data) {
		return Content.builder().data(data).charset(CHARSET).build();
	}

	private String fromAddress() {
		return "%s <%s>".formatted(sesProperties.senderName(), sesProperties.senderAddress());
	}

}
