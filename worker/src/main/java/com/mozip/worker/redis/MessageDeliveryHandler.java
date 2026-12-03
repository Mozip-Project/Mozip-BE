package com.mozip.worker.redis;

import java.time.LocalDateTime;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.worker.mail.MailSender;

import lombok.RequiredArgsConstructor;

// 결과 메일의 DB 상태를 보존한다. Redis ACK 실패 뒤에도 SUCCESS 전달은 다시 보내지 않는다.
@Component
@RequiredArgsConstructor
class MessageDeliveryHandler {
	private final MessageDeliveryRepository deliveries;
	private final MessageRepository messages;
	private final MailSender mailSender;

	MessageDeliveryStatus completedStatus(Map<String, String> payload) {
		if (!isMessageDelivery(payload)) return null;
		MessageDelivery delivery = find(payload);
		if (delivery == null) return MessageDeliveryStatus.SUCCESS;
		if (delivery.getStatus() == MessageDeliveryStatus.PENDING) return null;
		finishMessage(delivery);
		return delivery.getStatus();
	}

	void send(Map<String, String> payload) {
		MessageDelivery delivery = find(payload);
		if (delivery == null) return;
		if (delivery.getStatus() == MessageDeliveryStatus.PENDING) {
			mailSender.send(payload.get("to"), payload.get("subject"), payload.get("body"));
			delivery.markSuccess();
			deliveries.save(delivery);
		}
		finishMessage(delivery);
	}

	void failed(Map<String, String> payload, String reason) {
		if (!isMessageDelivery(payload)) return;
		MessageDelivery delivery = find(payload);
		if (delivery == null) return;
		if (delivery.getStatus() == MessageDeliveryStatus.PENDING) {
			delivery.markFailed("DELIVERY_UNCERTAIN".equals(reason)
				? "발송 결과 불확실: 제공자 확인 필요" : "메일 발송 재시도 초과");
			deliveries.save(delivery);
		}
		finishMessage(delivery);
	}

	private MessageDelivery find(Map<String, String> payload) {
		return deliveries.findById(Long.valueOf(payload.get("deliveryId"))).orElse(null);
	}

	private void finishMessage(MessageDelivery delivery) {
		// save가 커밋된 뒤 집계해야 여러 worker가 마지막 전달을 함께 완료해도 PENDING을 놓치지 않는다.
		messages.markSentIfNoPendingDeliveries(delivery.getMessage().getId(), LocalDateTime.now());
	}

	private boolean isMessageDelivery(Map<String, String> payload) {
		return "MESSAGE_DELIVERY".equals(payload.get("type"));
	}
}
