package com.mozip.domain.auth.service;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import com.mozip.domain.auth.config.LoginLimitProperties;
import com.mozip.domain.auth.exception.TokenErrorCode;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.security.jwt.JwtProperties;

import lombok.RequiredArgsConstructor;

// Redis Lua로 두 한도를 원자적으로 확인하고 성공/실패 모두 시도 횟수에 포함한다.
@Component
@RequiredArgsConstructor
public class LoginAttemptLimiter {

	private static final DefaultRedisScript<Long> TAKE = new DefaultRedisScript<>("""
		local wait = 0
		for i, key in ipairs(KEYS) do
		  if tonumber(redis.call('GET', key) or '0') >= tonumber(ARGV[i]) then
		    wait = math.max(wait, redis.call('TTL', key), 1)
		  end
		end
		if wait > 0 then return wait end
		for _, key in ipairs(KEYS) do
		  if redis.call('INCR', key) == 1 then redis.call('EXPIRE', key, ARGV[3]) end
		end
		return 0
		""", Long.class);

	private final StringRedisTemplate redisTemplate;
	private final LoginLimitProperties properties;
	private final JwtProperties jwtProperties;

	public void check(String ip, String account) {
		Long retryAfter;
		try {
			retryAfter = redisTemplate.execute(TAKE,
				List.of(key("ip", ip), key("account", account)),
				Integer.toString(properties.ipAttempts()), Integer.toString(properties.accountAttempts()),
				Integer.toString(properties.windowSeconds()));
		} catch (org.springframework.dao.DataAccessException e) {
			throw new BusinessException(TokenErrorCode.TOKEN_STORE_UNAVAILABLE);
		}
		if (retryAfter == null) {
			throw new BusinessException(TokenErrorCode.TOKEN_STORE_UNAVAILABLE);
		}
		if (retryAfter > 0) {
			throw new LoginRateLimitException(retryAfter);
		}
	}

	// 전화번호처럼 추측 가능한 값도 Redis 키만으로 사전 대입할 수 없도록 HMAC을 사용한다.
	private String key(String kind, String value) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(jwtProperties.secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return "auth:login:{limits}:" + kind + ":"
				+ HexFormat.of().formatHex(mac.doFinal((kind + ":" + value).getBytes(StandardCharsets.UTF_8)));
		} catch (java.security.GeneralSecurityException e) {
			throw new IllegalStateException("HMAC 초기화 실패", e);
		}
	}

	public static final class LoginRateLimitException extends BusinessException {
		private final long retryAfter;

		LoginRateLimitException(long retryAfter) {
			super(CommonErrorCode.TOO_MANY_REQUESTS);
			this.retryAfter = retryAfter;
		}

		public long retryAfter() {
			return retryAfter;
		}
	}
}
