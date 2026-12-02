package com.mozip.domain.notification.dto;

import com.mozip.domain.notification.entity.NotificationType;

// NotificationService.sendAll 입력 한 건. messageId/applicationId는 결과 안내·공지처럼 알림이
// 가리키는 메시지(와 그 지원서)가 있을 때만 값이 있음
public record NotificationRequest(
	Long userId,
	NotificationType type,
	Long organizationId,
	Long messageId,
	Long applicationId,
	String title,
	String linkUrl
) {
}
