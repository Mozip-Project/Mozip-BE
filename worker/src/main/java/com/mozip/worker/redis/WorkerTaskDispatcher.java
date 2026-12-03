package com.mozip.worker.redis;

import java.time.Instant;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.mozip.domain.school.repository.SchoolEmailVerificationCodeRepository;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.global.redis.WorkerTaskType;
import com.mozip.worker.mail.MailSender;
import com.mozip.worker.sms.SmsSender;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
class WorkerTaskDispatcher {
	private final MailSender mailSender;
	private final SmsSender smsSender;
	private final SchoolEmailVerificationCodeRepository schoolCodes;
	private final PhoneVerificationCodeRepository phoneCodes;
	private final MessageDeliveryHandler messageDeliveries;

	void send(Map<String, String> payload) {
		WorkerTaskType type = WorkerTaskType.valueOf(payload.getOrDefault("type", "SEND_MAIL"));
		if (type == WorkerTaskType.MESSAGE_DELIVERY) {
			messageDeliveries.send(payload);
			return;
		}
		String to = payload.get("to");
		if (type != WorkerTaskType.SEND_MAIL) {
			if (Instant.parse(payload.get("expiresAt")).isBefore(Instant.now())) return;
			var currentCode = type == WorkerTaskType.SCHOOL_VERIFICATION_MAIL
				? schoolCodes.findCode(to) : phoneCodes.findCode(to);
			if (currentCode.isEmpty() || !currentCode.get().equals(payload.get("verificationCode"))) return;
		}
		if (type == WorkerTaskType.PHONE_VERIFICATION_SMS) {
			smsSender.send(to, payload.get("text"));
		} else {
			mailSender.send(to, payload.get("subject"), payload.get("body"));
			if (type == WorkerTaskType.SCHOOL_VERIFICATION_MAIL) schoolCodes.markSent(to);
		}
	}
}
