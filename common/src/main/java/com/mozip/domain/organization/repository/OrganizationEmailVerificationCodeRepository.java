package com.mozip.domain.organization.repository;

import java.time.Duration;
import java.util.Optional;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

import com.mozip.global.email.EmailVerificationCodeStore;
import com.mozip.global.email.RedisEmailVerificationCodeStore;

// 단체 메일 인증 상태(재요청 간격, 인증번호, 틀린 횟수, 인증 완료 표시). 키는 organization:verify:{종류}:{메일}
@Repository
public class OrganizationEmailVerificationCodeRepository implements EmailVerificationCodeStore {

	private static final String NAMESPACE = "organization";

	public static final Duration CODE_TTL = RedisEmailVerificationCodeStore.CODE_TTL;
	public static final Duration REQUEST_COOLDOWN = RedisEmailVerificationCodeStore.REQUEST_COOLDOWN;
	public static final Duration CONFIRMED_TTL = RedisEmailVerificationCodeStore.CONFIRMED_TTL;
	public static final int MAX_ATTEMPTS = RedisEmailVerificationCodeStore.MAX_ATTEMPTS;

	private final EmailVerificationCodeStore codeStore;

	public OrganizationEmailVerificationCodeRepository(StringRedisTemplate redisTemplate) {
		this.codeStore = new RedisEmailVerificationCodeStore(redisTemplate, NAMESPACE);
	}

	@Override
	public boolean isOnCooldown(String email) {
		return codeStore.isOnCooldown(email);
	}

	@Override
	public void markRequested(String email) {
		codeStore.markRequested(email);
	}

	@Override
	public void saveCode(String email, String code) {
		codeStore.saveCode(email, code);
	}

	@Override
	public Optional<String> findCode(String email) {
		return codeStore.findCode(email);
	}

	@Override
	public void deleteCode(String email) {
		codeStore.deleteCode(email);
	}

	@Override
	public void recordWrongAttempt(String email) {
		codeStore.recordWrongAttempt(email);
	}

	@Override
	public boolean isConfirmed(String email) {
		return codeStore.isConfirmed(email);
	}

	@Override
	public void markConfirmed(String email) {
		codeStore.markConfirmed(email);
	}

	@Override
	public void deleteConfirmed(String email) {
		codeStore.deleteConfirmed(email);
	}

}
