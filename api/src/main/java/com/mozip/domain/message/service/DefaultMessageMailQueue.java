package com.mozip.domain.message.service;

import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.mail.service.MailTaskPublisher;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

// MailTaskStream(Redis Stream)에 결과 안내/공지 메일 작업을 적재. 실제 발송과 상태 반영은 worker (#200, 결정 005)
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultMessageMailQueue implements MessageMailQueue {

	private final MailTaskPublisher mailTaskPublisher;
	private final ObjectMapper objectMapper;

	@Override
	public void enqueue(Message message, List<MessageDelivery> deliveries) {
		if (deliveries.isEmpty()) {
			return;
		}
		// {이름}/{포지션} 치환에 필요한 값은 트랜잭션이 열려 있는 지금 미리 읽어 둠(지연 로딩은 커밋 뒤에 못 함)
		List<MailTask> tasks = deliveries.stream()
			.map(delivery -> buildTask(delivery, message.getSubject(), message.getBody()))
			.toList();
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				tasks.forEach(DefaultMessageMailQueue.this::publish);
			}
		});
	}

	private MailTask buildTask(MessageDelivery delivery, String subjectTemplate, String bodyTemplate) {
		Application application = delivery.getApplication();
		String name = extractName(application.getProfileSnapshot());
		String position = application.getPosition() == null ? "" : application.getPosition().getName();
		return new MailTask(delivery.getId(), delivery.getEmail(), substitute(subjectTemplate, name, position),
			substitute(bodyTemplate, name, position));
	}

	private void publish(MailTask task) {
		try {
			mailTaskPublisher.publishMessageDelivery(task.deliveryId(), task.to(), task.subject(), task.body());
		} catch (RuntimeException e) {
			// 커밋은 이미 끝났으니 되돌릴 트랜잭션이 없음. 그 전달 건은 PENDING에 남고 자동 재시도는 없음
			log.error("메일 작업 적재 실패(커밋 후): deliveryId={}, cause={}", task.deliveryId(), e.getClass().getSimpleName());
		}
	}

	private static String substitute(String template, String name, String position) {
		return template.replace("{이름}", name).replace("{포지션}", position);
	}

	private String extractName(String profileSnapshotJson) {
		JsonNode node = objectMapper.readTree(profileSnapshotJson).get("name");
		return node == null || node.isNull() ? "" : node.asString();
	}

	private record MailTask(Long deliveryId, String to, String subject, String body) {

	}

}
