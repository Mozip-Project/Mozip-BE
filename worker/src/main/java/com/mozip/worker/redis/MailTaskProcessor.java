package com.mozip.worker.redis;

import java.time.LocalDateTime;
import java.util.Map;

import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.global.redis.MailTaskStream;
import com.mozip.global.redis.WorkerTaskType;
import com.mozip.worker.mail.MailSender;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// MailTaskStreamListener(최초 처리)와 MailTaskRetrySweeper(재시도)가 같이 쓰는 발송+ACK 로직
@Slf4j
@Component
@RequiredArgsConstructor
class MailTaskProcessor {

	private final MailSender mailSender;
	private final StringRedisTemplate redisTemplate;
	private final MessageDeliveryRepository messageDeliveryRepository;
	private final MessageRepository messageRepository;

	// 성공하면 ACK하고 true. 실패하면 ACK 안 하고 false (pending에 남아 재시도 대상이 됨)
	boolean process(MapRecord<String, String, String> record) {
		Map<String, String> value = record.getValue();
		try {
			if (WorkerTaskType.valueOf(value.get("type")) == WorkerTaskType.MESSAGE_DELIVERY) {
				processMessageDelivery(value);
			} else {
				mailSender.send(value.get("to"), value.get("subject"), value.get("body"));
			}
			redisTemplate.opsForStream().acknowledge(MailTaskStream.CONSUMER_GROUP, record);
			return true;
		} catch (RuntimeException e) {
			log.warn("메일 작업 처리 실패: id={}, to={}, cause={}", record.getId(), value.get("to"), e.getClass().getSimpleName());
			return false;
		}
	}

	// 이미 처리된(SUCCESS/FAILED) 전달 건이면 보내지 않고 그대로 끝남(같은 작업이 두 번 와도 한 번만 발송).
	// 보낸 뒤 그 메시지의 PENDING 전달이 0건이면 Message를 SENT로 바꿈
	private void processMessageDelivery(Map<String, String> value) {
		Long deliveryId = Long.valueOf(value.get("deliveryId"));
		MessageDelivery delivery = messageDeliveryRepository.findById(deliveryId).orElse(null);
		if (delivery == null) {
			log.warn("존재하지 않는 전달 건이라 건너뜀: deliveryId={}", deliveryId);
			return;
		}
		if (delivery.getStatus() != MessageDeliveryStatus.PENDING) {
			return;
		}
		Long messageId = delivery.getMessage().getId();
		mailSender.send(value.get("to"), value.get("subject"), value.get("body"));
		delivery.markSuccess();
		messageDeliveryRepository.save(delivery);
		messageRepository.markSentIfNoPendingDeliveries(messageId, LocalDateTime.now());
	}

}
