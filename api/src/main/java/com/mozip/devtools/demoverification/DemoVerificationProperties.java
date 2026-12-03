package com.mozip.devtools.demoverification;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

// application.yml의 devtools.demo-verification.* 설정 (운영 시연용 휴대폰 인증 횟수 제한 해제)
// TestVerificationProperties(고정 인증번호, prod 금지)와 달리 실제 인증번호를 그대로 쓰고 SMS도 그대로 보낸다.
// phones에 있는 번호만 재요청 쿨다운과 틀린 코드 횟수 제한을 건너뛴다. prod에서도 켤 수 있어 대상 번호를 좁게 둔다
@ConfigurationProperties("devtools.demo-verification")
public record DemoVerificationProperties(
	@DefaultValue("false") boolean enabled,
	@DefaultValue List<String> phones
) {
}
