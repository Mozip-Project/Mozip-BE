package com.mozip.domain.organization.service;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.mozip.domain.mail.service.MailTaskPublisher;
import com.mozip.domain.organization.exception.OrganizationConflictReason;
import com.mozip.domain.organization.exception.OrganizationErrorCode;
import com.mozip.domain.organization.exception.OrganizationInputReason;
import com.mozip.domain.organization.repository.OrganizationEmailVerificationCodeRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 단체 공식 메일 인증. 인증번호 6자리, 5분 유효, 60초마다 재요청, 5번 틀리면 만료, 인증 완료 표시는 10분
// 미승인되지 않은 단체가 쓰는 메일은 요청 단계부터 막고, 등록할 때 한 번 더 확인함
@Service
@RequiredArgsConstructor
public class OrganizationEmailVerificationService {

	private static final SecureRandom RANDOM = new SecureRandom();
	private static final int EMAIL_MAX_LENGTH = 255;
	private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
	// 단체 id는 1부터라 0을 넘기면 아무 단체도 빼지 않음
	private static final long NO_ORGANIZATION = 0L;

	private final OrganizationEmailVerificationCodeRepository codeRepository;
	private final OrganizationRepository organizationRepository;
	private final MailTaskPublisher mailTaskPublisher;

	// 인증번호를 새로 만들어 메일 발송을 worker에 넘김. 새로 요청하면 이전 인증번호와 인증 완료 표시는 지워짐
	public boolean request(String rawEmail) {
		String email = normalize(rawEmail);
		requireNotUsed(email, null);
		if (codeRepository.isOnCooldown(email)) {
			throw new BusinessException(OrganizationErrorCode.TOO_MANY_REQUESTS).addContext("email", email);
		}

		String code = "%06d".formatted(RANDOM.nextInt(1_000_000));
		codeRepository.markRequested(email);
		codeRepository.saveCode(email, code);
		try {
			mailTaskPublisher.publishSendMail(email, "[모집] 단체 메일 인증번호",
				"단체 메일 인증을 요청하셨습니다. 인증번호: %s (5분 안에 입력해주세요)".formatted(code));
		} catch (RuntimeException e) {
			// worker로 넘기지 못했으니 다시 요청할 수 있게 방금 저장한 인증번호를 지움
			codeRepository.deleteCode(email);
			throw e;
		}
		return true;
	}

	// 맞으면 인증번호를 지우고 10분짜리 인증 완료 표시를 남김. 틀리거나 만료됐으면 false
	public boolean verify(String rawEmail, String code) {
		String email = normalize(rawEmail);
		if (codeRepository.isConfirmed(email)) {
			throw new BusinessException(OrganizationErrorCode.CONFLICT,
				OrganizationConflictReason.EMAIL_ALREADY_CONFIRMED).addContext("email", email);
		}
		String savedCode = codeRepository.findCode(email).orElse(null);
		if (savedCode == null) {
			return false;
		}
		if (!savedCode.equals(code)) {
			codeRepository.recordWrongAttempt(email);
			return false;
		}
		codeRepository.deleteCode(email);
		codeRepository.markConfirmed(email);
		return true;
	}

	// 앞뒤 공백을 지우고 소문자로. 형식이 틀리면 COMMON_400 EMAIL_INVALID
	public String normalize(String rawEmail) {
		String email = rawEmail == null ? "" : rawEmail.strip().toLowerCase(Locale.ROOT);
		if (email.length() > EMAIL_MAX_LENGTH || !EMAIL_PATTERN.matcher(email).matches()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, OrganizationInputReason.EMAIL_INVALID)
				.addContext("email", rawEmail);
		}
		return email;
	}

	// 미승인되지 않은 다른 단체가 쓰는 메일이면 ORG_409 EMAIL_ALREADY_USED. excludedOrganizationId는 재등록하는 단체 자신
	public void requireNotUsed(String email, Long excludedOrganizationId) {
		if (organizationRepository.existsByNormalizedEmail(email, ReviewStatus.REJECTED,
			excludedOrganizationId == null ? NO_ORGANIZATION : excludedOrganizationId)) {
			throw new BusinessException(OrganizationErrorCode.CONFLICT, OrganizationConflictReason.EMAIL_ALREADY_USED)
				.addContext("email", email);
		}
	}

	// 인증 완료 표시가 없거나 10분이 지났으면 COMMON_400 EMAIL_NOT_VERIFIED
	public void requireConfirmed(String email) {
		if (!codeRepository.isConfirmed(email)) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, OrganizationInputReason.EMAIL_NOT_VERIFIED)
				.addContext("email", email);
		}
	}

	// 등록이 커밋된 뒤에만 인증 완료 표시를 지워서, 등록이 롤백되면 같은 인증으로 다시 시도할 수 있게 함
	public void consumeAfterCommit(String email) {
		if (!TransactionSynchronizationManager.isSynchronizationActive()) {
			codeRepository.deleteConfirmed(email);
			return;
		}
		TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
			@Override
			public void afterCommit() {
				codeRepository.deleteConfirmed(email);
			}
		});
	}

}
