package com.mozip.worker.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.mozip.global.redis.MailTaskStream;
import com.mozip.worker.mail.MailSender;

class MailTaskProcessorTest {

	private final WorkerTaskDispatcher dispatcher = mock(WorkerTaskDispatcher.class);
	private final TaskDeliveryStore deliveries = mock(TaskDeliveryStore.class);
	private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
	@SuppressWarnings("unchecked")
	private final StreamOperations<String, String, String> streamOperations = mock(StreamOperations.class);
	private final MailTaskProcessor processor = new MailTaskProcessor(dispatcher, deliveries, mock(MessageDeliveryHandler.class));

	private final MapRecord<String, String, String> record = MapRecord.create(MailTaskStream.KEY,
		Map.of("to", "a@b.com", "subject", "제목", "body", "본문"));

	@Test
	@DisplayName("발송에 성공하면 ACK하고 true를 반환한다")
	void acknowledgesAndReturnsTrueOnSuccess() {
		when(deliveries.acquire(record)).thenReturn(1L);

		boolean result = processor.process(record);

		assertThat(result).isTrue();
		verify(dispatcher).send(record.getValue());
		verify(deliveries).complete(record);
	}

	@Test
	@DisplayName("발송에 실패하면 ACK하지 않고 false를 반환한다")
	void doesNotAcknowledgeAndReturnsFalseOnFailure() {
		when(deliveries.acquire(record)).thenReturn(1L);
		doThrow(new RuntimeException("SES 실패")).when(dispatcher).send(any());

		boolean result = processor.process(record);

		assertThat(result).isFalse();
		verify(deliveries, never()).complete(any());
	}

}
