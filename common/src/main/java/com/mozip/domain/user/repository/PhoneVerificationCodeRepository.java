package com.mozip.domain.user.repository;

import java.time.Duration;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import com.mozip.global.email.EmailVerificationCodeStore;
import com.mozip.global.email.RedisEmailVerificationCodeStore;

// 휴대폰 인증 전용 래퍼. EmailVerificationCodeStore(공통, namespace="phone")에 그대로 위임함.
// 학교 인증과 달리 worker 발송 상태를 조회하는 화면이 없어 상태 추적은 두지 않음
@Repository
public class PhoneVerificationCodeRepository implements EmailVerificationCodeStore {

	private static final String NAMESPACE = "phone";

	// 학교/단체 인증(기본 5분)과 달리 휴대폰 인증은 3분으로 더 짧게 둠(기획 결정)
	public static final Duration CODE_TTL = Duration.ofMinutes(3);
	public static final Duration REQUEST_COOLDOWN = RedisEmailVerificationCodeStore.REQUEST_COOLDOWN;
	public static final Duration CONFIRMED_TTL = RedisEmailVerificationCodeStore.CONFIRMED_TTL;
	public static final int MAX_ATTEMPTS = RedisEmailVerificationCodeStore.MAX_ATTEMPTS;

	private final EmailVerificationCodeStore codeStore;

	public PhoneVerificationCodeRepository(StringRedisTemplate redisTemplate) {
		this.codeStore = new RedisEmailVerificationCodeStore(redisTemplate, NAMESPACE, CODE_TTL);
	}

	@Override
	public boolean isOnCooldown(String phone) {
		return codeStore.isOnCooldown(phone);
	}

	@Override
	public void markRequested(String phone) {
		codeStore.markRequested(phone);
	}

	@Override
	public void saveCode(String phone, String code) {
		codeStore.saveCode(phone, code);
	}

	@Override
	public Optional<String> findCode(String phone) {
		return codeStore.findCode(phone);
	}

	@Override
	public void deleteCode(String phone) {
		codeStore.deleteCode(phone);
	}

	@Override
	public void recordWrongAttempt(String phone) {
		codeStore.recordWrongAttempt(phone);
	}

	@Override
	public boolean isConfirmed(String phone) {
		return codeStore.isConfirmed(phone);
	}

	@Override
	public void markConfirmed(String phone) {
		codeStore.markConfirmed(phone);
	}

	@Override
	public void deleteConfirmed(String phone) {
		codeStore.deleteConfirmed(phone);
	}

}
