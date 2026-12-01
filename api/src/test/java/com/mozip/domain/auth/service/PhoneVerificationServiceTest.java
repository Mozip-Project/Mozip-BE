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

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class PhoneVerificationServiceTest {

	@Autowired
	private PhoneVerificationService phoneVerificationService;

	@Autowired
	private StringRedisTemplate redisTemplate;

	private String phone() {
		return "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
	}

	@Test
	@DisplayName("인증번호를 요청하고 그 번호로 verifyPhone을 호출하면 true를 반환하고, 코드를 지우고 confirmed로 표시한다")
	void requestAndVerifyPhoneSucceedsAndMarksConfirmed() {
		String phone = phone();
		phoneVerificationService.requestPhoneVerification(phone);
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);
		assertThat(code).matches("\\d{6}");

		boolean result = phoneVerificationService.verifyPhone(phone, code);

		assertThat(result).isTrue();
		assertThat(redisTemplate.hasKey("phone:verify:code:" + phone)).isFalse();
		assertThat(redisTemplate.hasKey("phone:verify:confirmed:" + phone)).isTrue();
	}

	@Test
	@DisplayName("인증번호가 틀리면 에러 없이 false를 반환한다")
	void verifyPhoneReturnsFalseForWrongCode() {
		String phone = phone();
		phoneVerificationService.requestPhoneVerification(phone);

		assertThat(phoneVerificationService.verifyPhone(phone, "000000")).isFalse();
	}

	@Test
	@DisplayName("요청한 적 없는 인증번호를 확인하면 에러 없이 false를 반환한다")
	void verifyPhoneReturnsFalseWithoutRequesting() {
		assertThat(phoneVerificationService.verifyPhone(phone(), "123456")).isFalse();
	}

	@Test
	@DisplayName("틀린 횟수가 MAX_ATTEMPTS를 넘으면 맞는 코드를 다시 넣어도 false를 반환한다 (서버가 코드를 먼저 지움)")
	void invalidatesCodeAfterTooManyWrongAttempts() {
		String phone = phone();
		phoneVerificationService.requestPhoneVerification(phone);
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);

		for (int i = 0; i < PhoneVerificationCodeRepository.MAX_ATTEMPTS; i++) {
			assertThat(phoneVerificationService.verifyPhone(phone, "000000")).isFalse();
		}

		assertThat(phoneVerificationService.verifyPhone(phone, code)).isFalse();
	}

	@Test
	@DisplayName("짧은 시간에 반복 요청하면 USER_429를 던진다")
	void rejectsRepeatedRequestsWithinCooldown() {
		String phone = phone();
		phoneVerificationService.requestPhoneVerification(phone);

		assertThatThrownBy(() -> phoneVerificationService.requestPhoneVerification(phone))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.TOO_MANY_REQUESTS);
	}

	@Test
	@DisplayName("verifyPhone으로 확인한 적 없으면 verifyForSignup은 USER_403(PHONE_NOT_VERIFIED)을 던진다")
	void verifyForSignupRejectsUnconfirmedPhone() {
		String phone = phone();

		assertThatThrownBy(() -> phoneVerificationService.verifyForSignup(phone))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.PHONE_NOT_VERIFIED);
	}

	@Test
	@DisplayName("verifyPhone으로 확인을 마친 번호는 verifyForSignup을 통과한다")
	void verifyForSignupPassesForConfirmedPhone() {
		String phone = phone();
		phoneVerificationService.requestPhoneVerification(phone);
		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);
		phoneVerificationService.verifyPhone(phone, code);

		phoneVerificationService.verifyForSignup(phone);
	}

}
