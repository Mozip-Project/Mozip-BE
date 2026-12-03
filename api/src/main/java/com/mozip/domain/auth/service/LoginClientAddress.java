package com.mozip.domain.auth.service;

import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.stereotype.Component;

import com.mozip.domain.auth.config.LoginLimitProperties;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

// 신뢰한 프록시에서 온 요청만 X-Forwarded-For를 오른쪽부터 검사한다.
@Component
@RequiredArgsConstructor
public class LoginClientAddress {
	private final LoginLimitProperties properties;

	public String resolve(HttpServletRequest request) {
		String peer = request.getRemoteAddr();
		String forwarded = request.getHeader("X-Forwarded-For");
		if (!trusted(peer) || forwarded == null || forwarded.length() > 2048) return peer;
		String[] addresses = forwarded.split(",");
		for (int i = addresses.length - 1; i >= 0; i--) {
			String candidate = addresses[i].trim();
			if (!candidate.matches("[0-9a-fA-F:.]+")) return peer;
			try {
				// 형식을 검증하되 호스트 이름 DNS 조회는 하지 않는다.
				new IpAddressMatcher(candidate);
				if (!trusted(candidate)) return candidate;
			} catch (IllegalArgumentException e) {
				return peer;
			}
		}
		return peer;
	}

	private boolean trusted(String address) {
		return properties.trustedProxies().stream().anyMatch(cidr -> new IpAddressMatcher(cidr).matches(address));
	}
}
