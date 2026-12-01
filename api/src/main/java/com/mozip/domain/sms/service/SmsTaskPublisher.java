package com.mozip.domain.sms.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.mozip.domain.sms.exception.SmsErrorCode;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.redis.WorkerChannel;
import com.mozip.global.redis.WorkerTaskType;

import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

// 휴대폰 인증 문자 전용. 학교 인증 메일(MailTaskPublisher.publishSchoolVerificationMail)과 같은 방식(pub/sub, 재시도 없음)으로
// worker에 넘김. 코드가 금방 만료돼 재요청이 쉬우므로 재시도형 큐(MailTaskStream)는 쓰지 않음
@Component
@RequiredArgsConstructor
public class SmsTaskPublisher {

	private final StringRedisTemplate redisTemplate;
	private final ObjectMapper objectMapper;

	public void publishPhoneVerificationSms(String to, String text) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("type", WorkerTaskType.PHONE_VERIFICATION_SMS.name());
		payload.put("to", to);
		payload.put("text", text);
		try {
			redisTemplate.convertAndSend(WorkerChannel.TASKS, objectMapper.writeValueAsString(payload));
		} catch (DataAccessException | JacksonException e) {
			throw new BusinessException(SmsErrorCode.SEND_FAILED).addContext("cause", e.getClass().getSimpleName());
		}
	}

}
