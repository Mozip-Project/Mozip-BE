package com.mozip.worker.sms;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.mozip.domain.sms.exception.SmsErrorCode;
import com.mozip.global.exception.BusinessException;
import com.solapi.sdk.message.exception.SolapiEmptyResponseException;
import com.solapi.sdk.message.exception.SolapiMessageNotReceivedException;
import com.solapi.sdk.message.exception.SolapiUnknownException;
import com.solapi.sdk.message.model.Message;
import com.solapi.sdk.message.service.DefaultMessageService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "sms.provider", havingValue = "solapi")
public class SolapiSmsSender implements SmsSender {

	private final DefaultMessageService messageService;
	private final SolapiProperties solapiProperties;

	@Override
	public void send(String to, String text) {
		Message message = new Message();
		message.setFrom(solapiProperties.senderNumber());
		message.setTo(to);
		message.setText(text);
		try {
			messageService.send(message);
		} catch (SolapiMessageNotReceivedException e) {
			// failedMessageList의 statusCode/statusMessage에 실제 원인(발신번호 미등록, 포인트 부족 등)이 담김
			log.error("SOLAPI 문자 발송 실패: to={}, cause={}, message={}, failedMessages={}", to,
				e.getClass().getSimpleName(), e.getMessage(), e.getFailedMessageList());
			throw new BusinessException(SmsErrorCode.SEND_FAILED).addContext("cause", e.getClass().getSimpleName());
		} catch (SolapiEmptyResponseException | SolapiUnknownException e) {
			// 한도 초과, 일시 장애 등. worker가 이 작업을 best-effort로 처리하므로 여기서 던져도 호출자에게는 안 전달됨(로그만 남음)
			log.error("SOLAPI 문자 발송 실패: to={}, cause={}, message={}", to, e.getClass().getSimpleName(), e.getMessage());
			throw new BusinessException(SmsErrorCode.SEND_FAILED).addContext("cause", e.getClass().getSimpleName());
		}
	}

}
