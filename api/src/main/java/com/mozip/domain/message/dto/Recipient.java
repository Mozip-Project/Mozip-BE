package com.mozip.domain.message.dto;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.message.entity.MessageDelivery;

// 결과 안내를 받는 지원자 한 명. delivery가 null이면 아직 보내지 않았거나 이메일 경고로 빠진 것.
// interview는 면접 공고의 서류 결과 합격자에게만 채우고 아직 배정 전이면 null
public record Recipient(Application application, String email, EmailWarning emailWarning, String suggestedDomain,
	MessageDelivery delivery, Interview interview) {
}
