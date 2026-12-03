package com.mozip.domain.message.service;

import java.util.List;

import org.springframework.stereotype.Service;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageType;
import com.mozip.domain.notification.dto.NotificationRequest;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.service.NotificationService;

import lombok.RequiredArgsConstructor;

// 결과 안내/공지 MOZIP 알림 생성. A의 NotificationService(#48)를 부르는 실제 구현 (#201, 결정 005)
@Service
@RequiredArgsConstructor
public class DefaultMessageNotifier implements MessageNotifier {

	// 기획 확인 전까지 쓰는 고정 문구 (#201)
	private static final String DOC_RESULT_TITLE = "서류 결과가 발표됐어요";
	private static final String FINAL_RESULT_TITLE = "최종 결과가 발표됐어요";

	private final NotificationService notificationService;

	@Override
	public void notifyResult(Message message, List<Application> applications) {
		NotificationType type = message.getType() == MessageType.FINAL_RESULT
			? NotificationType.FINAL_RESULT : NotificationType.DOC_RESULT;
		String title = message.getType() == MessageType.FINAL_RESULT ? FINAL_RESULT_TITLE : DOC_RESULT_TITLE;
		notifyAll(message, applications, type, title);
	}

	@Override
	public void notifyNotice(Message message, List<Application> applications) {
		String title = message.getPosting().getOrganization().getName() + " 새로운 공지가 도착했어요";
		notifyAll(message, applications, NotificationType.POSTING_NOTICE, title);
	}

	// applications는 지원서 단위(결과 안내는 포지션마다 따로, 공지는 지원자당 하나로 묶어서 넘어옴).
	// 알림마다 그 지원서의 applicationId를 같이 남겨서, 나중에 Notification.message를 읽을 때 그 지원서 기준으로
	// {이름}/{포지션}을 치환할 수 있게 함
	private void notifyAll(Message message, List<Application> applications, NotificationType type, String title) {
		if (applications.isEmpty()) {
			return;
		}
		Long organizationId = message.getPosting().getOrganization().getId();
		List<NotificationRequest> requests = applications.stream()
			.map(application -> new NotificationRequest(application.getUser().getId(), type, organizationId,
				message.getId(), application.getId(), title, null))
			.toList();
		notificationService.sendAll(requests);
	}

}
