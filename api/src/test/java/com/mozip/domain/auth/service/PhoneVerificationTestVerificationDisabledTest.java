package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;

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
import com.mozip.domain.sms.service.SmsTaskPublisher;

// devtools.test-verification이 꺼져 있으면 phone-prefix와 같은 모양의 번호도 그대로(랜덤 코드, 실제 발송) 동작하는지 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
	"devtools.test-verification.enabled=false",
	"devtools.test-verification.phone-prefix=0199999"
})
@Transactional
class PhoneVerificationTestVerificationDisabledTest {

	@Autowired
	private PhoneVerificationService phoneVerificationService;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@MockitoBean
	private SmsTaskPublisher smsTaskPublisher;

	@Test
	@DisplayName("설정이 꺼져 있으면 테스트 번호 형식이어도 랜덤 코드로 저장되고 SMS 발송 작업을 넘긴다")
	void testPhoneBehavesNormallyWhenDisabled() {
		String phone = "0199999" + ThreadLocalRandom.current().nextInt(1000, 9999);

		phoneVerificationService.requestPhoneVerification(phone);

		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);
		assertThat(code).matches("\\d{6}");
		verify(smsTaskPublisher).publishPhoneVerificationSms(any(), any());
	}

}
