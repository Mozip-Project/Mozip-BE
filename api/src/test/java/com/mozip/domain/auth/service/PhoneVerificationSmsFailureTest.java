package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.sms.exception.SmsErrorCode;
import com.mozip.domain.sms.service.SmsTaskPublisher;
import com.mozip.global.exception.BusinessException;

// worker에 문자 작업을 못 넘기는 경우(Redis 발행 실패)를 흉내내, 방금 저장한 인증번호가 정리되는지 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class PhoneVerificationSmsFailureTest {

	@Autowired
	private PhoneVerificationService phoneVerificationService;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@MockitoBean
	private SmsTaskPublisher smsTaskPublisher;

	@Test
	@DisplayName("worker에 문자 작업을 못 넘기면 SMS_503을 던지고 방금 저장한 인증번호를 지운다")
	void cleansUpCodeWhenPublishFails() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
		doThrow(new BusinessException(SmsErrorCode.SEND_FAILED))
			.when(smsTaskPublisher)
			.publishPhoneVerificationSms(any(), any());

		assertThatThrownBy(() -> phoneVerificationService.requestPhoneVerification(phone))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(SmsErrorCode.SEND_FAILED);

		assertThat(redisTemplate.hasKey("phone:verify:code:" + phone)).isFalse();
	}

}
