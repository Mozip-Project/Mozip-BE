package com.mozip.domain.message.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.mail.service.MailTaskPublisher;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.User;

import tools.jackson.databind.ObjectMapper;

// enqueue는 Redis 적재를 트랜잭션 커밋 뒤로 미루므로, 실제 트랜잭션 없이 TransactionSynchronizationManager를
// 직접 열고 등록된 콜백을 손으로 실행해 "커밋 전에는 안 나가고, 커밋 뒤에 {이름}/{포지션}이 치환돼 나간다"만 확인
class DefaultMessageMailQueueTest {

	private final MailTaskPublisher mailTaskPublisher = mock(MailTaskPublisher.class);
	private final DefaultMessageMailQueue queue = new DefaultMessageMailQueue(mailTaskPublisher, new ObjectMapper());

	private final User sender = User.create("01000000000", "encoded", "운영진", false, LocalDateTime.now());
	private final User applicant = User.create("01000000001", "encoded", "지원자", false, LocalDateTime.now());
	private final Posting posting = Posting.create(null, "테스트 공고");
	private final Message message = Message.createNoticeSending(posting, sender, MessageTarget.ALL,
		"{이름}님, {포지션} 공지", "{이름}님은 {포지션}에 지원하셨습니다.");

	@AfterEach
	void tearDown() {
		if (TransactionSynchronizationManager.isSynchronizationActive()) {
			TransactionSynchronizationManager.clearSynchronization();
		}
	}

	@Test
	@DisplayName("커밋 전에는 적재하지 않고, 커밋 뒤에 이름과 포지션을 치환해 적재한다")
	void publishesAfterCommitWithSubstitution() {
		Position position = Position.create(posting, null, "프론트엔드", null, 0);
		Application application = withProfileSnapshot(Application.create(posting, position, applicant), "홍길동");
		MessageDelivery delivery = deliveryWithId(MessageDelivery.create(message, application, "a@gmail.com"), 1L);

		TransactionSynchronizationManager.initSynchronization();
		queue.enqueue(message, List.of(delivery));
		verify(mailTaskPublisher, never()).publishMessageDelivery(any(), any(), any(), any());

		runAfterCommit();

		verify(mailTaskPublisher).publishMessageDelivery(eq(1L), eq("a@gmail.com"), eq("홍길동님, 프론트엔드 공지"),
			eq("홍길동님은 프론트엔드에 지원하셨습니다."));
	}

	@Test
	@DisplayName("포지션이 없으면 빈 문자열로 치환한다")
	void substitutesEmptyPositionWhenMissing() {
		Application application = withProfileSnapshot(Application.create(posting, null, applicant), "홍길동");
		MessageDelivery delivery = deliveryWithId(MessageDelivery.create(message, application, "a@gmail.com"), 2L);

		TransactionSynchronizationManager.initSynchronization();
		queue.enqueue(message, List.of(delivery));
		runAfterCommit();

		verify(mailTaskPublisher).publishMessageDelivery(eq(2L), eq("a@gmail.com"), eq("홍길동님,  공지"),
			eq("홍길동님은 에 지원하셨습니다."));
	}

	@Test
	@DisplayName("커밋 뒤 적재가 실패해도 예외를 던지지 않는다(이미 커밋돼 되돌릴 트랜잭션이 없음)")
	void swallowsPublishFailureAfterCommit() {
		Application application = withProfileSnapshot(Application.create(posting, null, applicant), "홍길동");
		MessageDelivery delivery = deliveryWithId(MessageDelivery.create(message, application, "a@gmail.com"), 3L);
		doThrow(new RuntimeException("Redis 장애")).when(mailTaskPublisher)
			.publishMessageDelivery(any(), any(), any(), any());

		TransactionSynchronizationManager.initSynchronization();
		queue.enqueue(message, List.of(delivery));

		assertThatCode(this::runAfterCommit).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("전달 내역이 없으면 아무 것도 등록하지 않는다")
	void doesNothingWhenNoDeliveries() {
		TransactionSynchronizationManager.initSynchronization();
		queue.enqueue(message, List.of());

		assertThatCode(this::runAfterCommit).doesNotThrowAnyException();
		verify(mailTaskPublisher, never()).publishMessageDelivery(any(), any(), any(), any());
	}

	private void runAfterCommit() {
		TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
	}

	private static Application withProfileSnapshot(Application application, String name) {
		application.submit("{\"name\":\"" + name + "\"}", LocalDateTime.now());
		return application;
	}

	// id는 DB가 매길 값이라 테스트에서는 리플렉션으로 직접 채움
	private static MessageDelivery deliveryWithId(MessageDelivery delivery, Long id) {
		try {
			var field = MessageDelivery.class.getDeclaredField("id");
			field.setAccessible(true);
			field.set(delivery, id);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
		return delivery;
	}

}
