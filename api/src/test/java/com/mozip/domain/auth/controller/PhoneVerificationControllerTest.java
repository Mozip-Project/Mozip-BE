package com.mozip.domain.auth.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.graphql.test.tester.HttpGraphQlTester;

import com.mozip.TestcontainersConfiguration;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class PhoneVerificationControllerTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private StringRedisTemplate redisTemplate;

	@Test
	@DisplayName("인증번호를 요청하고 확인하면(verifyPhone) true를 반환하고, 코드를 지우고 confirmed로 표시한다")
	void requestAndVerifyPhoneSucceedsAndMarksConfirmed() {
		String phone = randomPhone();

		graphQlTester.document("""
			mutation($phone: String!) {
				requestPhoneVerification(phone: $phone)
			}
			""")
			.variable("phone", phone)
			.execute()
			.path("requestPhoneVerification").entity(Boolean.class).isEqualTo(true);

		String code = redisTemplate.opsForValue().get("phone:verify:code:" + phone);
		assertThat(code).isNotNull();

		graphQlTester.document("""
			mutation($phone: String!, $code: String!) {
				verifyPhone(phone: $phone, code: $code)
			}
			""")
			.variable("phone", phone)
			.variable("code", code)
			.execute()
			.path("verifyPhone").entity(Boolean.class).isEqualTo(true);

		assertThat(redisTemplate.hasKey("phone:verify:code:" + phone)).isFalse();
		assertThat(redisTemplate.hasKey("phone:verify:confirmed:" + phone)).isTrue();
	}

	@Test
	@DisplayName("requestPhoneVerification은 로그인 없이도(쿠키 없이) 호출할 수 있다")
	void requestPhoneVerificationIsPublic() {
		String phone = randomPhone();

		graphQlTester.document("""
			mutation($phone: String!) {
				requestPhoneVerification(phone: $phone)
			}
			""")
			.variable("phone", phone)
			.execute()
			.path("requestPhoneVerification").entity(Boolean.class).isEqualTo(true);

		assertThat(redisTemplate.opsForValue().get("phone:verify:code:" + phone)).isNotNull();
	}

	@Test
	@DisplayName("인증번호가 틀리면 에러 없이 false로 응답한다")
	void wrongCodeRespondsWithFalse() {
		String phone = randomPhone();
		graphQlTester.document("""
			mutation($phone: String!) {
				requestPhoneVerification(phone: $phone)
			}
			""")
			.variable("phone", phone)
			.execute();

		graphQlTester.document("""
			mutation($phone: String!, $code: String!) {
				verifyPhone(phone: $phone, code: $code)
			}
			""")
			.variable("phone", phone)
			.variable("code", "000000")
			.execute()
			.path("verifyPhone").entity(Boolean.class).isEqualTo(false);
	}

	private static String randomPhone() {
		return "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
	}

}
