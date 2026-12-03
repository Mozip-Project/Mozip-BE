package com.mozip.domain.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.entity.MessageType;
import com.mozip.domain.notification.dto.NotificationRequest;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.service.NotificationService;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.User;

class DefaultMessageNotifierTest {

	private final NotificationService notificationService = mock(NotificationService.class);
	private final DefaultMessageNotifier notifier = new DefaultMessageNotifier(notificationService);

	private final Organization organization = organizationWithId(Organization.create("테스트 단체", OrganizationType.CLUB,
		null, OrganizationScope.CAMPUS, null, true, null, null), 100L);
	private final Posting posting = Posting.create(organization, "테스트 공고");
	private final User sender = User.create("01000000000", "encoded", "운영진", false, LocalDateTime.now());
	private final User applicant = User.create("01000000001", "encoded", "지원자", false, LocalDateTime.now());

	@Test
	@DisplayName("notifyResult는 DOC_RESULT 메시지면 NotificationType.DOC_RESULT로, userId/organizationId/messageId/applicationId를 채워 보낸다")
	void notifyResultSendsDocResultType() {
		Message message = messageWithId(
			Message.create(posting, sender, MessageType.DOC_RESULT, MessageTarget.PASS, "제목", "본문"), 1L);
		Application application = applicationWithId(Application.create(posting, null, applicant), 10L);

		notifier.notifyResult(message, List.of(application));

		NotificationRequest request = captureSingleRequest();
		assertThat(request.type()).isEqualTo(NotificationType.DOC_RESULT);
		assertThat(request.userId()).isEqualTo(applicant.getId());
		assertThat(request.organizationId()).isEqualTo(organization.getId());
		assertThat(request.messageId()).isEqualTo(1L);
		assertThat(request.applicationId()).isEqualTo(10L);
	}

	@Test
	@DisplayName("notifyResult는 FINAL_RESULT 메시지면 NotificationType.FINAL_RESULT로 보낸다")
	void notifyResultSendsFinalResultType() {
		Message message = messageWithId(
			Message.create(posting, sender, MessageType.FINAL_RESULT, MessageTarget.PASS, "제목", "본문"), 2L);
		Application application = applicationWithId(Application.create(posting, null, applicant), 10L);

		notifier.notifyResult(message, List.of(application));

		assertThat(captureSingleRequest().type()).isEqualTo(NotificationType.FINAL_RESULT);
	}

	@Test
	@DisplayName("notifyNotice는 NotificationType.POSTING_NOTICE로, 제목에 단체명이 들어간 문구로 보낸다")
	void notifyNoticeUsesPostingNoticeTypeAndOrganizationNameInTitle() {
		Message message = messageWithId(
			Message.createNoticeSending(posting, sender, MessageTarget.ALL, "운영진이 쓴 제목", "본문"), 3L);
		Application application = applicationWithId(Application.create(posting, null, applicant), 11L);

		notifier.notifyNotice(message, List.of(application));

		NotificationRequest request = captureSingleRequest();
		assertThat(request.type()).isEqualTo(NotificationType.POSTING_NOTICE);
		assertThat(request.title()).isEqualTo("테스트 단체 새로운 공지가 도착했어요");
	}

	@Test
	@DisplayName("받는 사람이 없으면 NotificationService를 부르지 않는다")
	void doesNothingWhenNoApplications() {
		Message message = messageWithId(Message.createNoticeSending(posting, sender, MessageTarget.ALL, "제목", "본문"),
			4L);

		notifier.notifyNotice(message, List.of());

		verify(notificationService, never()).sendAll(any());
	}

	@SuppressWarnings("unchecked")
	private NotificationRequest captureSingleRequest() {
		ArgumentCaptor<List<NotificationRequest>> captor = ArgumentCaptor.forClass(List.class);
		verify(notificationService).sendAll(captor.capture());
		return captor.getValue().get(0);
	}

	private static Message messageWithId(Message message, Long id) {
		setId(message, id);
		return message;
	}

	private static Application applicationWithId(Application application, Long id) {
		setId(application, id);
		return application;
	}

	private static Organization organizationWithId(Organization organization, Long id) {
		setId(organization, id);
		return organization;
	}

	private static void setId(Object entity, Long id) {
		try {
			var field = entity.getClass().getDeclaredField("id");
			field.setAccessible(true);
			field.set(entity, id);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

}
