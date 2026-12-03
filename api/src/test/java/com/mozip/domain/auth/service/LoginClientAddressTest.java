package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import com.mozip.domain.auth.config.LoginLimitProperties;

class LoginClientAddressTest {
	private final LoginClientAddress addresses = new LoginClientAddress(
		new LoginLimitProperties(60, 10, 300, List.of("10.244.0.0/16")));

	@Test @DisplayName("외부 요청이 보낸 전달 헤더는 신뢰하지 않는다")
	void untrusted() {
		var request = new MockHttpServletRequest();
		request.setRemoteAddr("203.0.113.20");
		request.addHeader("X-Forwarded-For", "1.1.1.1");
		assertThat(addresses.resolve(request)).isEqualTo("203.0.113.20");
	}

	@Test @DisplayName("프록시가 덧붙인 실제 주소를 선택하고 왼쪽 위조 값은 무시한다")
	void trustedChain() {
		var request = new MockHttpServletRequest();
		request.setRemoteAddr("10.244.1.29");
		request.addHeader("X-Forwarded-For", "1.1.1.1, 203.0.113.20, 10.244.1.30");
		assertThat(addresses.resolve(request)).isEqualTo("203.0.113.20");
	}
}
