package com.mozip.domain.mail.service;

import java.time.Instant;
import java.util.Map;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import com.mozip.domain.mail.exception.MailErrorCode;
import com.mozip.domain.school.repository.SchoolEmailVerificationCodeRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.redis.WorkerTaskPublisher;
import com.mozip.global.redis.WorkerTaskType;

import lombok.RequiredArgsConstructor;

// 발행 성공은 큐 적재만 보장한다. worker가 전달 상태와 재시도를 관리한다 (결정 012).
@Component
@RequiredArgsConstructor
public class MailTaskPublisher {

	private final WorkerTaskPublisher taskPublisher;
	private final SchoolEmailVerificationCodeRepository codes;

	public void publishSendMail(String to, String subject, String body) {
		publish(WorkerTaskType.SEND_MAIL, Map.of("to", to, "subject", subject, "body", body));
	}

	public void publishMessageDelivery(Long deliveryId, String to, String subject, String body) {
		publish(WorkerTaskType.MESSAGE_DELIVERY, Map.of("deliveryId", deliveryId.toString(),
			"to", to, "subject", subject, "body", body));
	}

	public void publishSchoolVerificationMail(String to, String subject, String body) {
		try {
			publish(WorkerTaskType.SCHOOL_VERIFICATION_MAIL, Map.of(
				"to", to, "subject", subject, "body", body,
				"verificationCode", codes.findCode(to).orElseThrow(),
				"expiresAt", Instant.now().plus(SchoolEmailVerificationCodeRepository.CODE_TTL).toString()));
		} catch (DataAccessException e) {
			throw failure(e);
		}
	}

	private void publish(WorkerTaskType type, Map<String, String> fields) {
		try {
			taskPublisher.publish(type, fields);
		} catch (DataAccessException e) {
			throw failure(e);
		}
	}

	private static BusinessException failure(DataAccessException error) {
		return new BusinessException(MailErrorCode.SEND_FAILED).addContext("cause", error.getClass().getSimpleName());
	}
}
