package com.mozip.domain.message.dto;

import java.time.LocalDateTime;

import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.entity.MessageType;

// Notification.message 응답. Message와 달리 지원자에게 필요한 내용만 담고(받는 사람 목록, 발송자 없음),
// body는 알림을 받은 지원자의 지원서 기준으로 {이름}/{포지션}이 치환된 값
public record NotificationMessage(Long id, MessageType type, MessageTarget target, String subject, String body,
	LocalDateTime createdAt) {
}
