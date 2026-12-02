package com.mozip.worker.redis;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.global.redis.MailTaskStream;
import com.mozip.global.redis.WorkerTaskType;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// MailTaskStream.KEY의 pending(ACK 안 된) 항목을 주기적으로 살펴 재시도하거나 DLQ로 옮김.
// 최초 시도 포함 총 4번 전달될 때까지 재시도하고, 60초 이상 idle된 항목만 대상으로 함(처리 중인데 뺏는 걸 방지)
@Slf4j
@Component
@RequiredArgsConstructor
public class MailTaskRetrySweeper {

	// 최초 시도(1) + 재시도(MAX_DELIVERY_COUNT - 1)까지 총 시도 횟수 기준
	private static final int MAX_DELIVERY_COUNT = 4;
	private static final Duration RETRY_IDLE = Duration.ofSeconds(60);
	private static final int SWEEP_BATCH_SIZE = 100;

	private final StringRedisTemplate redisTemplate;
	private final MailTaskProcessor processor;
	private final MessageDeliveryRepository messageDeliveryRepository;
	private final MessageRepository messageRepository;

	@Scheduled(fixedDelay = 30_000)
	public void sweep() {
		PendingMessages pending;
		try {
			pending = redisTemplate.opsForStream().pending(
				MailTaskStream.KEY,
				Consumer.from(MailTaskStream.CONSUMER_GROUP, MailTaskStream.CONSUMER_NAME),
				Range.unbounded(),
				SWEEP_BATCH_SIZE);
		} catch (RuntimeException e) {
			log.warn("mail-tasks pending 조회 실패: cause={}", e.getClass().getSimpleName());
			return;
		}

		for (PendingMessage message : pending) {
			if (message.getElapsedTimeSinceLastDelivery().compareTo(RETRY_IDLE) < 0) {
				continue;
			}
			if (message.getTotalDeliveryCount() >= MAX_DELIVERY_COUNT) {
				moveToDeadLetter(message.getId());
			} else {
				retry(message.getId());
			}
		}
	}

	private void retry(RecordId id) {
		claim(id).forEach(processor::process);
	}

	private void moveToDeadLetter(RecordId id) {
		for (MapRecord<String, String, String> record : claim(id)) {
			Map<String, String> value = record.getValue();
			redisTemplate.opsForStream().add(StreamRecords.newRecord().ofMap(value).withStreamKey(MailTaskStream.DLQ_KEY));
			redisTemplate.opsForStream().acknowledge(MailTaskStream.CONSUMER_GROUP, record);
			log.error("메일 작업 최대 재시도 초과, DLQ로 이동: id={}, to={}", record.getId(), value.get("to"));
			if (WorkerTaskType.valueOf(value.get("type")) == WorkerTaskType.MESSAGE_DELIVERY) {
				markDeliveryFailed(Long.valueOf(value.get("deliveryId")));
			}
		}
	}

	// DLQ로 옮겨서 더 이상 재시도하지 않는 전달 건은 FAILED로 남김. 이미 처리된(PENDING 아님) 전달 건이면
	// 건너뜀(같은 작업이 두 번 처리된 경우). FAILED도 더는 PENDING이 아니므로 마지막 건이면 Message를 SENT로 바꿈
	private void markDeliveryFailed(Long deliveryId) {
		MessageDelivery delivery = messageDeliveryRepository.findById(deliveryId).orElse(null);
		if (delivery == null || delivery.getStatus() != MessageDeliveryStatus.PENDING) {
			return;
		}
		Long messageId = delivery.getMessage().getId();
		delivery.markFailed("메일 발송 재시도 초과");
		messageDeliveryRepository.save(delivery);
		messageRepository.markSentIfNoPendingDeliveries(messageId, LocalDateTime.now());
	}

	private List<MapRecord<String, String, String>> claim(RecordId id) {
		return redisTemplate.<String, String>opsForStream().claim(MailTaskStream.KEY, MailTaskStream.CONSUMER_GROUP,
			MailTaskStream.CONSUMER_NAME, XClaimOptions.minIdle(RETRY_IDLE).ids(id));
	}

}
