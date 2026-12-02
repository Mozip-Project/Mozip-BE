package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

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

// devtools.test-verification이 켜졌을 때 PhoneVerificationService가 테스트 번호와 그 외 번호를 다르게 다루는지 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
	"devtools.test-verification.enabled=true",
	"devtools.test-verification.phone-prefix=0199999",
	"devtools.test-verification.code=000000"
})
@Transactional
class PhoneVerificationTestVerificationTest {

	@Autowired
	private PhoneVerificationService phoneVerificationService;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@MockitoBean
	private SmsTaskPublisher smsTaskPublisher;

	@Test
	@DisplayName("테스트 번호면 고정 코드로 저장되고 SMS 발송 작업을 넘기지 않는다")
	void fixedCodeForTestPhoneWithoutPublishing() {
		String phone = "0199999" + ThreadLocalRandom.current().nextInt(1000, 9999);

		boolean result = phoneVerificationService.requestPhoneVerification(phone);

		assertThat(result).isTrue();
		assertThat(redisTemplate.opsForValue().get("phone:verify:code:" + phone)).isEqualTo("000000");
		verifyNoInteractions(smsTaskPublisher);
	}

	@Test
	@DisplayName("테스트 대상이 아닌 번호는 기존처럼 랜덤 코드로 저장되고 SMS 발송 작업을 넘긴다")
	void randomCodeForNonTestPhoneWithPublishing() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);

		boolean result = phoneVerificationService.requestPhoneVerification(phone);

		assertThat(result).isTrue();
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);
		assertThat(code).matches("\\d{6}");
		assertThat(code).isNotEqualTo("000000");
		verify(smsTaskPublisher).publishPhoneVerificationSms(any(), any());
	}

}
