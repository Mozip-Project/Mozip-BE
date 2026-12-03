package com.mozip.devtools.demoverification;

import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

// 운영 시연 중 재요청 쿨다운, 틀린 코드 횟수 제한에 걸리지 않을 번호. phones에 정확히 일치하는 번호만 대상(접두사 매칭 아님)
// TestVerificationTargets와 달리 prod에서도 켤 수 있고, 인증번호는 그대로 랜덤 생성해 실제 SMS로 보낸다
@Slf4j
@Component
public class DemoVerificationTargets {

	private final DemoVerificationProperties properties;

	public DemoVerificationTargets(DemoVerificationProperties properties) {
		this.properties = properties;
		if (properties.enabled() && !properties.phones().isEmpty()) {
			log.warn("시연용 휴대폰 인증 제한 해제가 켜져 있습니다. phones={}", properties.phones());
		}
	}

	public boolean isTarget(String phone) {
		return properties.enabled() && properties.phones().contains(phone);
	}

}
