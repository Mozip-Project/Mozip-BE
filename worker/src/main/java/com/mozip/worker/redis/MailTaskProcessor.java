package com.mozip.worker.redis;

import java.util.Map;

import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.stereotype.Component;

import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.worker.mail.RetryableMailException;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// MailTaskStreamListener(최초 처리)와 MailTaskRetrySweeper(재시도)가 같이 쓰는 발송+ACK 로직
@Slf4j
@Component
@RequiredArgsConstructor
class MailTaskProcessor {

	private final WorkerTaskDispatcher dispatcher;
	private final TaskDeliveryStore deliveries;
	private final MessageDeliveryHandler messageDeliveries;

	// 불확실한 외부 발송은 DLQ로 격리하고, 접수 전 일시 거부만 재시도한다.
	boolean process(MapRecord<String, String, String> record) {
		Map<String, String> value = record.getValue();
		try {
			MessageDeliveryStatus completed = messageDeliveries.completedStatus(value);
			if (completed == MessageDeliveryStatus.FAILED) {
				deliveries.deadLetter(record, "PREVIOUSLY_FAILED");
				return false;
			}
			if (completed == MessageDeliveryStatus.SUCCESS) {
				deliveries.complete(record);
				return true;
			}
			long state = deliveries.acquire(record);
			if (state == 0) return false;
			if (state == -1) {
				deliveries.deadLetter(record, "DELIVERY_UNCERTAIN");
				return false;
			}
			if (state == 1) dispatcher.send(value);
			deliveries.complete(record);
			return true;
		} catch (RetryableMailException e) {
			try {
				deliveries.retryRejected(record);
			} catch (RuntimeException storeError) {
				log.warn("재시도 상태 저장 실패: id={}", record.getId());
			}
			return false;
		} catch (RuntimeException e) {
			log.warn("작업 처리 실패: id={}, cause={}", record.getId(), e.getClass().getSimpleName());
			return false;
		}
	}

}
