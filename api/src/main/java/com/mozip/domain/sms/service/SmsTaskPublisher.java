package com.mozip.domain.sms.service;

import java.time.Instant;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import com.mozip.domain.sms.exception.SmsErrorCode;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.redis.WorkerTaskPublisher;
import com.mozip.global.redis.WorkerTaskType;

import lombok.RequiredArgsConstructor;

// 재시작 중에도 유지되는 스트림에 넣고, worker는 만료되거나 교체된 코드를 발송하지 않는다.
@Component
@RequiredArgsConstructor
public class SmsTaskPublisher {

	private final WorkerTaskPublisher taskPublisher;
	private final PhoneVerificationCodeRepository codes;

	public void publishPhoneVerificationSms(String to, String text) {
		try {
			taskPublisher.publish(WorkerTaskType.PHONE_VERIFICATION_SMS, Map.of(
				"to", to, "text", text, "verificationCode", codes.findCode(to).orElseThrow(),
				"expiresAt", Instant.now().plus(PhoneVerificationCodeRepository.CODE_TTL).toString()));
		} catch (DataAccessException e) {
			throw new BusinessException(SmsErrorCode.SEND_FAILED).addContext("cause", e.getClass().getSimpleName());
		}
	}
}
