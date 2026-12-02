package com.mozip.devtools.testverification;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.core.env.Environment;
import org.springframework.util.StringUtils;

// application.yml의 devtools.test-verification.* 설정 (개발 서버 회원가입 테스트용 고정 인증번호)
// 켜면 phone-prefix로 시작하는 번호, email-domain으로 끝나는 메일은 실제 발송 없이 code로 바로 인증됨 (allowedProfiles의 프로필에서만 가능)
@ConfigurationProperties("devtools.test-verification")
public record TestVerificationProperties(
	@DefaultValue("false") boolean enabled,
	@DefaultValue("000000") String code,
	@DefaultValue("") String phonePrefix,
	@DefaultValue("") String emailDomain,
	@DefaultValue("local") List<String> allowedProfiles
) {

	// 설정으로 허용 목록을 바꿔도 운영에서는 절대 켤 수 없음
	private static final String PRODUCTION_PROFILE = "prod";

	// enabled가 꺼져 있으면 검사하지 않음(AuthBypassProperties와 달리 이 빈은 항상 등록되어 꺼진 상태로도 떠야 함)
	// 켜진 상태로 허용되지 않은 프로필이면 예외 발생(앱 시작 실패). 활성 프로필이 모두 허용 목록에 있어야 함
	public void validateProfiles(Environment environment) {
		if (!enabled) {
			return;
		}
		List<String> profiles = allowedProfiles.stream()
			.filter(StringUtils::hasText)
			.map(String::trim)
			.filter(profile -> !PRODUCTION_PROFILE.equals(profile))
			.toList();
		List<String> currentProfiles = currentProfiles(environment);
		if (profiles.isEmpty() || !profiles.containsAll(currentProfiles)) {
			throw new IllegalStateException(
				"devtools.test-verification.enabled는 " + profiles + " 프로필에서만 켤 수 있습니다. "
					+ "현재 프로필: " + currentProfiles);
		}
	}

	// 활성 프로필이 없으면 Spring이 default 프로필로 동작하므로 그것으로 검사
	private static List<String> currentProfiles(Environment environment) {
		String[] activeProfiles = environment.getActiveProfiles();
		return List.of(activeProfiles.length > 0 ? activeProfiles : environment.getDefaultProfiles());
	}

}
