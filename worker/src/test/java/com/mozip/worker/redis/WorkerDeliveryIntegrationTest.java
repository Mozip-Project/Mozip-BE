package com.mozip.worker.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.*;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.mozip.domain.school.repository.SchoolEmailVerificationCodeRepository;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.global.redis.*;
import com.mozip.worker.mail.MailSender;
import com.mozip.worker.sms.SmsSender;

@Testcontainers
class WorkerDeliveryIntegrationTest {
	@Container static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
	static LettuceConnectionFactory connection;
	static StringRedisTemplate template;
	MailSender mail;
	SmsSender sms;
	TaskDeliveryStore store;
	MailTaskProcessor processor;
	WorkerTaskPublisher publisher;

	@BeforeAll static void connect() {
		connection = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
		connection.afterPropertiesSet(); template = new StringRedisTemplate(connection);
	}
	@AfterAll static void close() { connection.destroy(); }

	@BeforeEach void setup() {
		template.getConnectionFactory().getConnection().serverCommands().flushDb();
		new MailTaskStreamConfig().ensureConsumerGroup(template);
		mail = mock(MailSender.class); sms = mock(SmsSender.class);
		var messageDeliveries = mock(MessageDeliveryHandler.class);
		store = new TaskDeliveryStore(template, messageDeliveries);
		processor = new MailTaskProcessor(new WorkerTaskDispatcher(mail, sms,
			new SchoolEmailVerificationCodeRepository(template), new PhoneVerificationCodeRepository(template), messageDeliveries), store, messageDeliveries);
		publisher = new WorkerTaskPublisher(template);
	}
	MapRecord<String,String,String> read(String consumer) {
		var records = template.<String,String>opsForStream().read(Consumer.from(MailTaskStream.CONSUMER_GROUP, consumer),
			StreamReadOptions.empty().count(1), StreamOffset.create(MailTaskStream.KEY, ReadOffset.lastConsumed()));
		return records.isEmpty() ? null : records.getFirst();
	}
	void publish() { publisher.publish(WorkerTaskType.SEND_MAIL, Map.of("to","fake@example.invalid","subject","test","body","synthetic")); }

	@Test @DisplayName("DB 실패 상태를 기록하지 못하면 원본을 ACK하지 않아 다시 회수할 수 있다")
	void databaseFailureBeforeDeadLetterKeepsPending() {
		var handler = mock(MessageDeliveryHandler.class);
		var deliveryStore = new TaskDeliveryStore(template, handler);
		publisher.publish(WorkerTaskType.MESSAGE_DELIVERY, Map.of("deliveryId", "7", "to", "test@example.invalid"));
		var record = read("worker-a");
		deliveryStore.acquire(record);
		doThrow(new RuntimeException("database unavailable")).when(handler).failed(any(), anyString());
		assertThatThrownBy(() -> deliveryStore.deadLetter(record, "DELIVERY_UNCERTAIN")).isInstanceOf(RuntimeException.class);
		assertThat(template.opsForStream().pending(MailTaskStream.KEY, MailTaskStream.CONSUMER_GROUP).getTotalPendingMessages()).isEqualTo(1);
		assertThat(template.opsForStream().size(MailTaskStream.DLQ_KEY)).isZero();
	}

	@Test @DisplayName("worker 중단 중 적재한 작업을 한 소비자만 받고 ACK 후 재처리해도 재발송하지 않는다")
	void durableAndDeduplicated() {
		publish();
		var record = read("worker-a");
		assertThat(read("worker-b")).isNull();
		assertThat(processor.process(record)).isTrue();
		template.opsForStream().add(MapRecord.create(MailTaskStream.KEY, record.getValue()));
		assertThat(processor.process(read("worker-b"))).isTrue();
		verify(mail, times(1)).send(anyString(), anyString(), anyString());
		assertThat(template.opsForStream().pending(MailTaskStream.KEY, MailTaskStream.CONSUMER_GROUP).getTotalPendingMessages()).isZero();
		assertThat(template.opsForStream().size(MailTaskStream.KEY)).isZero();
	}

	@Test @DisplayName("접수하지 않은 명시적 일시 거부는 pending을 유지하고 다음 시도에 발송한다")
	void retryKnownRejection() {
		publish(); var record = read("worker-a");
		doThrow(new com.mozip.worker.mail.RetryableMailException(new RuntimeException("throttled")))
			.doNothing().when(mail).send(anyString(), anyString(), anyString());
		assertThat(processor.process(record)).isFalse();
		assertThat(processor.process(record)).isTrue();
		verify(mail, times(2)).send(anyString(), anyString(), anyString());
	}

	@Test @DisplayName("발송 뒤 Redis 기록 실패로 결과가 불확실하면 재발송 없이 DLQ에 한 번만 격리한다")
	void uncertainDelivery() {
		publish(); var record = read("dead-worker");
		store.acquire(record);
		template.opsForValue().set(store.key(record), Long.toString(Instant.now().minusSeconds(180).getEpochSecond()));
		processor.process(record);
		processor.process(record);
		verifyNoInteractions(mail, sms);
		assertThat(template.opsForStream().size(MailTaskStream.DLQ_KEY)).isEqualTo(1);
	}

	@Test @DisplayName("인증 작업도 내구성 큐로 전달되고 만료 또는 교체된 코드는 발송하지 않는다")
	void verificationLifecycle() {
		var codes = new PhoneVerificationCodeRepository(template);
		codes.saveCode("01000000000", "123456");
		publisher.publish(WorkerTaskType.PHONE_VERIFICATION_SMS, Map.of("to","01000000000","text","fake",
			"verificationCode","123456","expiresAt",Instant.now().plusSeconds(60).toString()));
		assertThat(processor.process(read("worker-a"))).isTrue();
		verify(sms).send("01000000000","fake");
		publisher.publish(WorkerTaskType.PHONE_VERIFICATION_SMS, Map.of("to","01000000000","text","expired",
			"verificationCode","123456","expiresAt",Instant.now().minusSeconds(1).toString()));
		processor.process(read("worker-b"));
		verify(sms, times(1)).send(anyString(), anyString());
	}

	@Test @DisplayName("다른 소비자가 남긴 pending도 회수하여 처리한다")
	void reclaimsDeadConsumer() {
		publish(); var record = read("dead-worker");
		template.opsForStream().claim(MailTaskStream.KEY, MailTaskStream.CONSUMER_GROUP, "dead-worker",
			org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions.minIdle(java.time.Duration.ZERO)
				.ids(record.getId()).idle(java.time.Duration.ofSeconds(90)));
		new MailTaskRetrySweeper(template, processor, store, new WorkerIdentity()).sweep();
		verify(mail).send(anyString(),anyString(),anyString());
		assertThat(template.opsForStream().pending(MailTaskStream.KEY, MailTaskStream.CONSUMER_GROUP).getTotalPendingMessages()).isZero();
	}
}
