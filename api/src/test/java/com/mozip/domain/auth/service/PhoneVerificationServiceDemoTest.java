package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.user.exception.UserErrorCode;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.global.exception.BusinessException;

// devtools.demo-verification이 켜져 있을 때 대상 번호와 그 외 번호의 동작 차이를 확인 (#246)
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"devtools.demo-verification.enabled=true",
	"devtools.demo-verification.phones=01099998888"})
@Transactional
class PhoneVerificationServiceDemoTest {

	private static final String DEMO_PHONE = "01099998888";

	@Autowired
	private PhoneVerificationService phoneVerificationService;

	@Autowired
	private StringRedisTemplate redisTemplate;

	private String otherPhone() {
		return "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
	}

	@Test
	@DisplayName("시연 번호는 쿨다운 안에 다시 요청해도 USER_429 없이 새 인증번호를 받는다")
	void demoPhoneSkipsCooldown() {
		phoneVerificationService.requestPhoneVerification(DEMO_PHONE);
		String firstCode = redisTemplate.opsForValue().get("phone:verify:code:" + DEMO_PHONE);

		phoneVerificationService.requestPhoneVerification(DEMO_PHONE);
		String secondCode = redisTemplate.opsForValue().get("phone:verify:code:" + DEMO_PHONE);

		assertThat(secondCode).matches("\\d{6}");
		assertThat(phoneVerificationService.verifyPhone(DEMO_PHONE, secondCode)).isTrue();
	}

	@Test
	@DisplayName("시연 번호는 틀린 코드를 MAX_ATTEMPTS번 넘게 넣어도 맞는 코드로 통과한다 (코드가 무효화되지 않음)")
	void demoPhoneSkipsMaxAttempts() {
		phoneVerificationService.requestPhoneVerification(DEMO_PHONE);
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + DEMO_PHONE);

		for (int i = 0; i < PhoneVerificationCodeRepository.MAX_ATTEMPTS + 1; i++) {
			assertThat(phoneVerificationService.verifyPhone(DEMO_PHONE, "000000")).isFalse();
		}

		assertThat(phoneVerificationService.verifyPhone(DEMO_PHONE, code)).isTrue();
	}

	@Test
	@DisplayName("시연 설정이 켜져 있어도 대상이 아닌 번호는 그대로 쿨다운 제한을 받는다")
	void nonDemoPhoneStillHasCooldown() {
		String phone = otherPhone();
		phoneVerificationService.requestPhoneVerification(phone);

		assertThatThrownBy(() -> phoneVerificationService.requestPhoneVerification(phone))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.TOO_MANY_REQUESTS);
	}

	@Test
	@DisplayName("시연 설정이 켜져 있어도 대상이 아닌 번호는 틀린 횟수 제한을 그대로 받는다")
	void nonDemoPhoneStillHasMaxAttempts() {
		String phone = otherPhone();
		phoneVerificationService.requestPhoneVerification(phone);
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);

		for (int i = 0; i < PhoneVerificationCodeRepository.MAX_ATTEMPTS; i++) {
			assertThat(phoneVerificationService.verifyPhone(phone, "000000")).isFalse();
		}

		assertThat(phoneVerificationService.verifyPhone(phone, code)).isFalse();
	}

}
