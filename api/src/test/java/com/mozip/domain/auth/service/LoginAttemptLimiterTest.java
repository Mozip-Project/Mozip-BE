package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.mozip.domain.auth.config.LoginLimitProperties;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.security.jwt.JwtProperties;

@Testcontainers
class LoginAttemptLimiterTest {
	@Container static final GenericContainer<?> redis = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
	static LettuceConnectionFactory connection;
	static StringRedisTemplate template;

	@BeforeAll static void connect() {
		connection = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
		connection.afterPropertiesSet();
		template = new StringRedisTemplate(connection);
	}
	@AfterAll static void close() { connection.destroy(); }

	private LoginAttemptLimiter limiter(int ip, int account, int seconds) {
		return new LoginAttemptLimiter(template, new LoginLimitProperties(ip, account, seconds, java.util.List.of()),
			new JwtProperties("local-limiter-test-only", Duration.ofHours(1), Duration.ofDays(1)));
	}

	@Test @DisplayName("계정 한도는 다른 IP에서도 공유되고 거부 응답에 대기 시간이 있다")
	void accountAcrossIps() {
		var limiter = limiter(10, 2, 60);
		String account = UUID.randomUUID().toString();
		limiter.check("1", account); limiter.check("2", account);
		assertThatThrownBy(() -> limiter.check("3", account))
			.isInstanceOfSatisfying(LoginAttemptLimiter.LoginRateLimitException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.TOO_MANY_REQUESTS);
				assertThat(e.retryAfter()).isBetween(1L, 60L);
			});
	}

	@Test @DisplayName("다른 계정을 사용해도 같은 IP의 한도를 우회하지 못한다")
	void ipAcrossAccounts() {
		var limiter = limiter(2, 10, 60);
		String ip = UUID.randomUUID().toString();
		limiter.check(ip, "a"); limiter.check(ip, "b");
		assertThatThrownBy(() -> limiter.check(ip, "c"))
			.isInstanceOf(LoginAttemptLimiter.LoginRateLimitException.class);
	}

	@Test @DisplayName("만료된 제한은 해제되고 Redis 키에는 IP와 계정 원문이 없다")
	void expiration() throws Exception {
		var limiter = limiter(1, 1, 1);
		String ip = "ip-" + UUID.randomUUID(), account = "phone-" + UUID.randomUUID();
		limiter.check(ip, account);
		assertThat(template.keys("auth:login:*")).noneMatch(key -> key.contains(ip) || key.contains(account));
		Thread.sleep(1100);
		limiter.check(ip, account);
	}
}
