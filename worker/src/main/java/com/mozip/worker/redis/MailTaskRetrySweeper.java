package com.mozip.worker.redis;

import java.time.Duration;
import java.util.List;

import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.mozip.global.redis.MailTaskStream;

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
	private final TaskDeliveryStore deliveries;
	private final WorkerIdentity identity;
	private String cursor;

	@Scheduled(fixedDelay = 30_000)
	public void sweep() {
		PendingMessages pending;
		try {
			pending = redisTemplate.opsForStream().pending(
				MailTaskStream.KEY,
				MailTaskStream.CONSUMER_GROUP,
				cursor == null ? Range.unbounded() : Range.rightUnbounded(Range.Bound.exclusive(cursor)),
				SWEEP_BATCH_SIZE);
		} catch (RuntimeException e) {
			log.warn("mail-tasks pending 조회 실패: cause={}", e.getClass().getSimpleName());
			return;
		}

		cursor = pending.size() < SWEEP_BATCH_SIZE ? null : pending.get(pending.size() - 1).getId().getValue();
		for (PendingMessage message : pending) {
			if (message.getElapsedTimeSinceLastDelivery().compareTo(RETRY_IDLE) < 0) {
				continue;
			}
			try {
				if (message.getTotalDeliveryCount() >= MAX_DELIVERY_COUNT) moveToDeadLetter(message.getId());
				else retry(message.getId());
			} catch (RuntimeException e) {
				log.warn("작업 회수 실패: id={}, cause={}", message.getId(), e.getClass().getSimpleName());
			}
		}
	}

	private void retry(RecordId id) {
		claim(id).forEach(processor::process);
	}

	private void moveToDeadLetter(RecordId id) {
		for (MapRecord<String, String, String> record : claim(id)) {
			deliveries.deadLetter(record, "RETRY_EXHAUSTED");
			log.error("작업 최대 재시도 초과, DLQ로 이동: id={}", record.getId());
		}
	}

	private List<MapRecord<String, String, String>> claim(RecordId id) {
		return redisTemplate.<String, String>opsForStream().claim(MailTaskStream.KEY, MailTaskStream.CONSUMER_GROUP,
			identity.name(), XClaimOptions.minIdle(RETRY_IDLE).ids(id));
	}

}
