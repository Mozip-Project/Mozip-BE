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
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.global.redis.MailTaskStream;
import com.mozip.worker.mail.MailSender;

class MailTaskProcessorTest {

	private final MailSender mailSender = mock(MailSender.class);
	private final StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
	@SuppressWarnings("unchecked")
	private final StreamOperations<String, String, String> streamOperations = mock(StreamOperations.class);
	private final MessageDeliveryRepository messageDeliveryRepository = mock(MessageDeliveryRepository.class);
	private final MessageRepository messageRepository = mock(MessageRepository.class);
	private final MailTaskProcessor processor =
		new MailTaskProcessor(mailSender, redisTemplate, messageDeliveryRepository, messageRepository);

	private final MapRecord<String, String, String> sendMailRecord = MapRecord.create(MailTaskStream.KEY,
		Map.of("type", "SEND_MAIL", "to", "a@b.com", "subject", "제목", "body", "본문"));

	@BeforeEach
	void setUp() {
		when(redisTemplate.<String, String>opsForStream()).thenReturn(streamOperations);
	}

	@Test
	@DisplayName("SEND_MAIL 발송에 성공하면 ACK하고 true를 반환한다")
	void acknowledgesAndReturnsTrueOnSuccess() {
		boolean result = processor.process(sendMailRecord);

		assertThat(result).isTrue();
		verify(mailSender).send("a@b.com", "제목", "본문");
		verify(streamOperations).acknowledge(eq(MailTaskStream.CONSUMER_GROUP), eq(sendMailRecord));
	}

	@Test
	@DisplayName("SEND_MAIL 발송에 실패하면 ACK하지 않고 false를 반환한다")
	void doesNotAcknowledgeAndReturnsFalseOnFailure() {
		doThrow(new RuntimeException("SES 실패")).when(mailSender).send(anyString(), anyString(), anyString());

		boolean result = processor.process(sendMailRecord);

		assertThat(result).isFalse();
		verify(streamOperations, never()).acknowledge(any(), any(MapRecord.class));
	}

	@Test
	@DisplayName("MESSAGE_DELIVERY이고 PENDING이면 보낸 뒤 SUCCESS로 바꾸고 메시지 SENT 전환을 시도한다")
	void sendsAndMarksSuccessForPendingDelivery() {
		MapRecord<String, String, String> record = messageDeliveryRecord();
		Message message = mock(Message.class);
		when(message.getId()).thenReturn(42L);
		MessageDelivery delivery = mock(MessageDelivery.class);
		when(delivery.getStatus()).thenReturn(MessageDeliveryStatus.PENDING);
		when(delivery.getMessage()).thenReturn(message);
		when(messageDeliveryRepository.findById(7L)).thenReturn(Optional.of(delivery));

		boolean result = processor.process(record);

		assertThat(result).isTrue();
		verify(mailSender).send("a@b.com", "제목", "본문");
		verify(delivery).markSuccess();
		verify(messageDeliveryRepository).save(delivery);
		verify(messageRepository).markSentIfNoPendingDeliveries(eq(42L), any());
		verify(streamOperations).acknowledge(eq(MailTaskStream.CONSUMER_GROUP), eq(record));
	}

	@Test
	@DisplayName("MESSAGE_DELIVERY인데 이미 PENDING이 아니면 보내지 않고 ACK만 한다(같은 작업이 두 번 와도 중복 발송 방지)")
	void skipsSendingWhenDeliveryAlreadyProcessed() {
		MapRecord<String, String, String> record = messageDeliveryRecord();
		MessageDelivery delivery = mock(MessageDelivery.class);
		when(delivery.getStatus()).thenReturn(MessageDeliveryStatus.SUCCESS);
		when(messageDeliveryRepository.findById(7L)).thenReturn(Optional.of(delivery));

		boolean result = processor.process(record);

		assertThat(result).isTrue();
		verify(mailSender, never()).send(any(), any(), any());
		verify(streamOperations).acknowledge(eq(MailTaskStream.CONSUMER_GROUP), eq(record));
	}

	@Test
	@DisplayName("MESSAGE_DELIVERY 발송에 실패하면 ACK하지 않고 false를 반환한다")
	void doesNotAcknowledgeMessageDeliveryOnSendFailure() {
		MapRecord<String, String, String> record = messageDeliveryRecord();
		MessageDelivery delivery = mock(MessageDelivery.class);
		when(delivery.getStatus()).thenReturn(MessageDeliveryStatus.PENDING);
		when(messageDeliveryRepository.findById(7L)).thenReturn(Optional.of(delivery));
		doThrow(new RuntimeException("SES 실패")).when(mailSender).send(anyString(), anyString(), anyString());

		boolean result = processor.process(record);

		assertThat(result).isFalse();
		verify(delivery, never()).markSuccess();
		verify(streamOperations, never()).acknowledge(any(), any(MapRecord.class));
	}

	private MapRecord<String, String, String> messageDeliveryRecord() {
		return MapRecord.create(MailTaskStream.KEY,
			Map.of("type", "MESSAGE_DELIVERY", "deliveryId", "7", "to", "a@b.com", "subject", "제목", "body", "본문"));
	}

}
