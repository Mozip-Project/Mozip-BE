package com.mozip.worker.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.domain.message.entity.MessageStatus;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.redis.MailTaskStream;
import com.mozip.global.redis.WorkerTaskPublisher;
import com.mozip.global.redis.WorkerTaskType;
import com.mozip.worker.mail.MailSender;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
	"spring.config.location=optional:classpath:worker-runtime-test.properties",
	"spring.main.web-application-type=servlet", "management.server.port=0",
	"management.endpoints.web.exposure.include=health,prometheus",
	"management.prometheus.metrics.export.enabled=true",
	"aws.s3.region=ap-northeast-2", "aws.s3.bucket=unused-test-bucket",
	"mail.provider=logging", "sms.provider=logging", "worker.legacy-pubsub-enabled=false"
})
class WorkerRuntimeTest {
	@Autowired WorkerTaskPublisher publisher;
	@Autowired WorkerQueueMetrics metrics;
	@Autowired Environment environment;
	@Autowired MessageRepository messages;
	@Autowired MessageDeliveryRepository deliveries;
	@Autowired OrganizationRepository organizations;
	@Autowired PostingRepository postings;
	@Autowired UserRepository users;
	@Autowired ApplicationRepository applications;
	@Autowired StringRedisTemplate redis;
	@Autowired TaskDeliveryStore deliveryStore;
	@Autowired MailTaskProcessor processor;
	@MockitoBean MailSender sender;

	@Test @DisplayName("기동한 worker가 큐 메일을 실제 리스너로 소비하고 관리 포트에 지표를 노출한다")
	void runtimeDeliveryAndMetrics() throws Exception {
		publisher.publish(WorkerTaskType.SEND_MAIL, Map.of("to", "runtime@example.invalid", "subject", "synthetic", "body", "test"));
		verify(sender, timeout(10000)).send("runtime@example.invalid", "synthetic", "test");
		metrics.collect();
		String port = environment.getProperty("local.management.port");
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/actuator/prometheus")).build();
		var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("worker_tasks_backlog", "jvm_memory_used_bytes", "hikaricp_connections");
	}

	@Test @DisplayName("결과 메일은 DB 전달 ID로 처리하고 DB 성공 뒤 ACK 재처리에서도 중복 발송하지 않는다")
	void messageDeliveryAndReplay() {
		var fixture = seedMessage();
		publishMessage(fixture);
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
			assertThat(deliveries.findById(fixture.deliveryId()).orElseThrow().getStatus()).isEqualTo(MessageDeliveryStatus.SUCCESS);
			assertThat(messages.findById(fixture.messageId()).orElseThrow().getStatus()).isEqualTo(MessageStatus.SENT);
			assertThat(redis.opsForStream().size(MailTaskStream.KEY)).isZero();
		});
		String stateKey = MailTaskStream.KEY + ":delivery:" + fixture.deliveryId();
		redis.opsForValue().set(stateKey, Long.toString(Instant.now().minusSeconds(180).getEpochSecond()));
		publishMessage(fixture);
		await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
			assertThat(redis.opsForValue().get(stateKey)).isEqualTo("SENT");
			assertThat(redis.opsForStream().size(MailTaskStream.KEY)).isZero();
		});
		verify(sender, times(1)).send(fixture.email(), "result", "synthetic");
	}

	@Test @DisplayName("결과가 불확실한 메일은 DB 실패 사유와 DLQ를 남기고 다시 보내지 않는다")
	void uncertainMessageDelivery() {
		var fixture = seedMessage();
		doThrow(new RuntimeException("synthetic provider timeout"))
			.when(sender).send(fixture.email(), "result", "synthetic");
		publishMessage(fixture);
		verify(sender, timeout(10000)).send(fixture.email(), "result", "synthetic");
		var record = redis.<String, String>opsForStream().range(MailTaskStream.KEY, Range.unbounded()).stream()
			.filter(item -> fixture.deliveryId().toString().equals(item.getValue().get("deliveryId"))).findFirst().orElseThrow();
		redis.opsForValue().set(deliveryStore.key(record), Long.toString(Instant.now().minusSeconds(180).getEpochSecond()));
		assertThat(processor.process(record)).isFalse();
		var failed = deliveries.findById(fixture.deliveryId()).orElseThrow();
		assertThat(failed.getStatus()).isEqualTo(MessageDeliveryStatus.FAILED);
		assertThat(failed.getFailReason()).contains("불확실");
		assertThat(messages.findById(fixture.messageId()).orElseThrow().getStatus()).isEqualTo(MessageStatus.SENT);
		assertThat(redis.opsForValue().get(deliveryStore.key(record))).isEqualTo("DEAD");
		assertThat(processor.process(record)).isFalse();
		assertThat(redis.<String, String>opsForStream().range(MailTaskStream.DLQ_KEY, Range.unbounded()).stream()
			.filter(item -> fixture.deliveryId().toString().equals(item.getValue().get("deliveryId"))).toList())
			.singleElement().satisfies(item -> assertThat(item.getValue().get("failureReason")).isEqualTo("DELIVERY_UNCERTAIN"));
		verify(sender, times(1)).send(fixture.email(), "result", "synthetic");
	}

	private void publishMessage(MessageFixture fixture) {
		publisher.publish(WorkerTaskType.MESSAGE_DELIVERY, Map.of("deliveryId", fixture.deliveryId().toString(),
			"to", fixture.email(), "subject", "result", "body", "synthetic"));
	}

	private MessageFixture seedMessage() {
		String suffix = UUID.randomUUID().toString().substring(0, 8);
		var organization = organizations.save(Organization.create("runtime " + suffix, OrganizationType.CLUB,
			null, OrganizationScope.CAMPUS, null, true, null, null));
		var posting = postings.save(Posting.create(organization, "synthetic"));
		var senderUser = users.save(User.create("rt" + suffix + "s", "encoded", "sender", false, LocalDateTime.now()));
		var applicant = users.save(User.create("rt" + suffix + "a", "encoded", "applicant", false, LocalDateTime.now()));
		var application = applications.save(Application.create(posting, null, applicant));
		var message = messages.save(Message.createNoticeSending(posting, senderUser, MessageTarget.ALL, "result", "synthetic"));
		String email = suffix + "@example.invalid";
		var delivery = deliveries.save(MessageDelivery.create(message, application, email));
		return new MessageFixture(message.getId(), delivery.getId(), email);
	}

	private record MessageFixture(Long messageId, Long deliveryId, String email) { }
}
