package com.mozip.devtools.testverification;

import java.util.List;
import java.util.Optional;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import lombok.extern.slf4j.Slf4j;

// 개발 서버에서 회원가입 흐름을 끝까지 테스트할 수 있게, 테스트 번호/메일이면 고정 인증번호를 내려줌
// 설정이 꺼져 있으면 항상 빈 값을 반환해 서비스 쪽에서는 null 분기 없이 그대로 씀
// 생성 시점에 TestVerificationProperties.validateProfiles를 불러, 허용되지 않은 프로필(특히 prod)에서 켜져 있으면 앱 시작을 막음
@Slf4j
@Component
public class TestVerificationTargets {

	private final TestVerificationProperties properties;

	public TestVerificationTargets(TestVerificationProperties properties, Environment environment) {
		properties.validateProfiles(environment);
		this.properties = properties;
		if (properties.enabled()) {
			log.warn("테스트용 고정 인증번호가 켜져 있습니다. phone-prefix={}, email-domain={} (프로필: {})",
				properties.phonePrefix(), properties.emailDomain(), List.of(environment.getActiveProfiles()));
		}
	}

	public Optional<String> fixedCodeForPhone(String phone) {
		if (!properties.enabled() || !StringUtils.hasText(properties.phonePrefix())) {
			return Optional.empty();
		}
		return phone != null && phone.startsWith(properties.phonePrefix())
			? Optional.of(properties.code())
			: Optional.empty();
	}

	public Optional<String> fixedCodeForEmail(String email) {
		if (!properties.enabled() || !StringUtils.hasText(properties.emailDomain())) {
			return Optional.empty();
		}
		return email != null && email.endsWith("@" + properties.emailDomain())
			? Optional.of(properties.code())
			: Optional.empty();
	}

}
