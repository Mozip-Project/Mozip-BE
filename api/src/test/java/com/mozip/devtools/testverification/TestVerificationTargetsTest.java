package com.mozip.devtools.testverification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class TestVerificationTargetsTest {

	@Test
	@DisplayName("켜져 있으면 phone-prefix로 시작하는 번호에 고정 코드를 내려준다")
	void fixedCodeForTestPhone() {
		TestVerificationTargets targets = targets(true, "0199999", "");

		assertThat(targets.fixedCodeForPhone("01999990000")).contains("000000");
	}

	@Test
	@DisplayName("켜져 있어도 phone-prefix로 시작하지 않으면 빈 값을 반환한다")
	void noFixedCodeForOtherPhone() {
		TestVerificationTargets targets = targets(true, "0199999", "");

		assertThat(targets.fixedCodeForPhone("01000000000")).isEmpty();
	}

	@Test
	@DisplayName("켜져 있으면 email-domain으로 끝나는 메일에 고정 코드를 내려준다")
	void fixedCodeForTestEmail() {
		TestVerificationTargets targets = targets(true, "", "test.mozip.dev");

		assertThat(targets.fixedCodeForEmail("student@test.mozip.dev")).contains("000000");
	}

	@Test
	@DisplayName("켜져 있어도 email-domain으로 끝나지 않으면 빈 값을 반환한다")
	void noFixedCodeForOtherEmail() {
		TestVerificationTargets targets = targets(true, "", "test.mozip.dev");

		assertThat(targets.fixedCodeForEmail("student@real-school.ac.kr")).isEmpty();
	}

	@Test
	@DisplayName("꺼져 있으면 테스트 대상 값이어도 항상 빈 값을 반환한다")
	void disabledAlwaysEmpty() {
		TestVerificationTargets targets = targets(false, "0199999", "test.mozip.dev");

		assertThat(targets.fixedCodeForPhone("01999990000")).isEmpty();
		assertThat(targets.fixedCodeForEmail("student@test.mozip.dev")).isEmpty();
	}

	@Test
	@DisplayName("허용되지 않은 프로필에서 켜면 생성 시점에 예외를 던져 앱이 시작되지 않는다")
	void failsToStartOnDisallowedProfile() {
		TestVerificationProperties properties = new TestVerificationProperties(true, "000000", "", "",
			List.of("dev"));
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("prod");

		assertThatThrownBy(() -> new TestVerificationTargets(properties, environment))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("prod");
	}

	private static TestVerificationTargets targets(boolean enabled, String phonePrefix, String emailDomain) {
		TestVerificationProperties properties = new TestVerificationProperties(enabled, "000000", phonePrefix,
			emailDomain, List.of("local"));
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles("local");
		return new TestVerificationTargets(properties, environment);
	}

}
