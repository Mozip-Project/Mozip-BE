package com.mozip.domain.auth.service;

import java.security.SecureRandom;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.mozip.devtools.demoverification.DemoVerificationTargets;
import com.mozip.devtools.testverification.TestVerificationTargets;
import com.mozip.domain.sms.service.SmsTaskPublisher;
import com.mozip.domain.user.exception.UserErrorCode;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PhoneVerificationService {

	private static final SecureRandom RANDOM = new SecureRandom();

	private final PhoneVerificationCodeRepository codeRepository;
	private final UserRepository userRepository;
	private final SmsTaskPublisher smsTaskPublisher;
	private final TestVerificationTargets testVerificationTargets;
	private final DemoVerificationTargets demoVerificationTargets;

	// 로그인 없이도 호출 가능(@public). 이미 가입된 번호면 USER_001, 60초 안에 다시 요청하면 USER_429
	// 테스트 번호(devtools.test-verification)면 고정 코드를 저장하고 SMS 발송 작업은 넘기지 않음
	// 시연 번호(devtools.demo-verification)는 쿨다운만 건너뛰고 인증번호는 그대로 랜덤 생성해 실제 SMS로 보냄
	@Transactional
	public boolean requestPhoneVerification(String phone) {
		if (userRepository.existsByPhone(phone)) {
			throw new BusinessException(UserErrorCode.DUPLICATE_PHONE).addContext("phone", phone);
		}
		if (!demoVerificationTargets.isTarget(phone) && codeRepository.isOnCooldown(phone)) {
			throw new BusinessException(UserErrorCode.TOO_MANY_REQUESTS).addContext("phone", phone);
		}

		Optional<String> fixedCode = testVerificationTargets.fixedCodeForPhone(phone);
		String code = fixedCode.orElseGet(PhoneVerificationService::generateCode);
		codeRepository.markRequested(phone);
		codeRepository.saveCode(phone, code);
		if (fixedCode.isPresent()) {
			return true;
		}
		try {
			smsTaskPublisher.publishPhoneVerificationSms(phone, smsText(code));
		} catch (RuntimeException e) {
			// worker로 작업을 넘기지 못함. 다시 요청해야 하므로 방금 저장한 인증번호는 지움
			codeRepository.deleteCode(phone);
			throw e;
		}
		return true;
	}

	// 가입 폼의 나머지 입력을 채우기 전에 코드가 맞는지 확인. 로그인 불필요(@public).
	// 코드 불일치/만료는 에러 없이 false만 반환함(틀린 코드 기록 같은 부수효과는 남음, 시연 번호는 기록하지 않아 횟수로 무효화되지 않음).
	// 성공하면 코드는 지우고 confirmed로 표시(10분), 실제 가입(verifyForSignup)은 이 표시만 확인함
	@Transactional
	public boolean verifyPhone(String phone, String code) {
		String savedCode = codeRepository.findCode(phone).orElse(null);
		if (savedCode == null) {
			return false;
		}
		if (!savedCode.equals(code)) {
			if (!demoVerificationTargets.isTarget(phone)) {
				codeRepository.recordWrongAttempt(phone);
			}
			return false;
		}
		codeRepository.deleteCode(phone);
		codeRepository.markConfirmed(phone);
		return true;
	}

	// 회원가입 시 휴대폰 인증 여부만 확인(읽기 전용, Redis confirmed 표시를 지우지 않음). verifyPhone으로
	// confirmed 표시가 남아 있어야 하고(10분 안에 가입해야 함), 없으면 USER_403.
	// 여기서 지우지 않는 이유는 학교 인증과 같음(verifyForSignup 문서 참고): User 저장(DB)과 Redis가 같은 트랜잭션으로
	// 안 묶여서, 저장이 실패해도 Redis 삭제는 롤백되지 않음. 가입이 끝난 뒤(completeSignupVerification)에만 지움
	public void verifyForSignup(String phone) {
		if (!codeRepository.isConfirmed(phone)) {
			throw new BusinessException(UserErrorCode.PHONE_NOT_VERIFIED).addContext("phone", phone);
		}
	}

	// 가입 성공 뒤 confirmed 표시를 지워 재사용을 막음. 트랜잭션이 실제로 커밋된 뒤에만 지워서, User 저장이
	// 실패해 트랜잭션이 롤백돼도 confirmed 표시가 먼저 사라지는 일이 없게 함(재시도 가능하게 둠)
	public void completeSignupVerification(String phone) {
		runAfterCommit(() -> codeRepository.deleteConfirmed(phone));
	}

	private void runAfterCommit(Runnable action) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			action.run();
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				action.run();
			}
		});
	}

	private static String generateCode() {
		return "%06d".formatted(RANDOM.nextInt(1_000_000));
	}

	private static String smsText(String code) {
		return "[모집] 인증번호 [%s]를 입력해주세요. (5분 안에 입력해주세요)".formatted(code);
	}

}
