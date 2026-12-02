package com.mozip.devtools.testverification;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class TestVerificationPropertiesTest {

	@Test
	@DisplayName("꺼져 있으면 허용되지 않은 프로필에서도 통과한다")
	void disabledSkipsProfileCheck() {
		TestVerificationProperties properties = properties(false, "local");

		assertThatCode(() -> properties.validateProfiles(environment("prod"))).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("켜져 있고 허용된 프로필이면 통과한다")
	void enabledAllowedProfile() {
		TestVerificationProperties properties = properties(true, "local", " dev ");

		assertThatCode(() -> properties.validateProfiles(environment("local"))).doesNotThrowAnyException();
		assertThatCode(() -> properties.validateProfiles(environment("dev"))).doesNotThrowAnyException();
	}

	@Test
	@DisplayName("켜져 있고 허용되지 않은 프로필이면 예외를 던져 앱이 시작되지 않는다")
	void enabledNotAllowedProfile() {
		assertThatThrownBy(() -> properties(true, "local", "dev").validateProfiles(environment("stage")))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("stage");
	}

	@Test
	@DisplayName("설정으로 prod를 허용 목록에 넣어도 켜져 있으면 prod에서는 켤 수 없다")
	void productionNeverAllowed() {
		assertThatThrownBy(() -> properties(true, "local", "prod").validateProfiles(environment("prod")))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("prod");
	}

	private static TestVerificationProperties properties(boolean enabled, String... allowedProfiles) {
		return new TestVerificationProperties(enabled, "000000", "", "", List.of(allowedProfiles));
	}

	private static MockEnvironment environment(String... profiles) {
		MockEnvironment environment = new MockEnvironment();
		environment.setActiveProfiles(profiles);
		return environment;
	}

}
