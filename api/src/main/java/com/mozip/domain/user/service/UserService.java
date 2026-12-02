package com.mozip.domain.user.service;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.repository.AnswerRepository;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.auth.exception.AuthErrorCode;
import com.mozip.domain.auth.repository.RefreshTokenRepository;
import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.posting.repository.ScrapRepository;
import com.mozip.domain.school.entity.SchoolVerification;
import com.mozip.domain.school.entity.SchoolVerificationMethod;
import com.mozip.domain.school.repository.SchoolVerificationRepository;
import com.mozip.domain.sms.service.SmsTaskPublisher;
import com.mozip.domain.user.dto.Me;
import com.mozip.domain.user.dto.NotificationSettings;
import com.mozip.domain.user.dto.UpdateProfileInput;
import com.mozip.domain.user.entity.Grade;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.exception.UserErrorCode;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class UserService {

	private static final SecureRandom RANDOM = new SecureRandom();

	private final UserRepository userRepository;
	private final MemberRepository memberRepository;
	private final ApplicationRepository applicationRepository;
	private final AnswerRepository answerRepository;
	private final ScrapRepository scrapRepository;
	private final RefreshTokenRepository refreshTokenRepository;
	private final PhoneVerificationCodeRepository phoneVerificationCodeRepository;
	private final SmsTaskPublisher smsTaskPublisher;
	private final SchoolVerificationRepository schoolVerificationRepository;

	public Me me(Long userId) {
		return toMe(findUser(userId));
	}

	// null인 필드는 바꾸지 않음. profileImageUrl/department/contactEmail은 빈 문자열이면 지움(null로 저장)
	@Transactional
	public Me updateProfile(Long userId, UpdateProfileInput input) {
		User user = findUser(userId);
		String name = input.name() == null ? user.getName() : input.name();
		String profileImageUrl = resolveProfileImageUrl(input.profileImageUrl(), user.getProfileImageUrl());
		String department = resolveOptional(input.department(), user.getDepartment());
		Grade grade = input.grade() == null ? user.getGrade() : input.grade();
		String contactEmail = resolveOptional(input.contactEmail(), user.getContactEmail());
		user.updateProfile(name, profileImageUrl, department, grade, contactEmail);
		return toMe(user);
	}

	// 대표자로 있는 단체가 남아 있으면 USER_409. 제출 전 지원서는 삭제, 제출된 지원서는 취소 표시만 하고 보존,
	// 스크랩 삭제, 운영진 소속 해제 후 status를 WITHDRAWN으로 바꾸고 모든 기기의 refresh token을 지움
	@Transactional
	public void withdraw(Long userId) {
		User user = findUser(userId);
		if (memberRepository.existsByUserIdAndRoleAndLeftAtIsNull(userId, MemberRole.REPRESENTATIVE)) {
			throw new BusinessException(UserErrorCode.REPRESENTATIVE_ORGANIZATION_REMAINS)
				.addContext("userId", userId);
		}
		LocalDateTime now = LocalDateTime.now();

		List<Application> drafts = applicationRepository.findAllByUserAndStatusOrderByCreatedAtDesc(user,
			ApplicationStatus.DRAFT);
		drafts.forEach(draft -> {
			answerRepository.deleteAllByApplication(draft);
			applicationRepository.delete(draft);
		});
		applicationRepository.findAllByUserAndStatusOrderByCreatedAtDesc(user, ApplicationStatus.SUBMITTED)
			.forEach(application -> application.withdraw(now));

		scrapRepository.deleteAllByUser(user);

		memberRepository.findAllByUserIdAndLeftAtIsNull(userId).forEach(member -> member.leave(now));
		user.leaveOrganization(false);

		user.withdraw();
		refreshTokenRepository.deleteAllByUserId(userId);
	}

	// 로그인 필요. 이미 다른 회원이 쓰는 번호면 USER_001, 60초 안에 다시 요청하면 USER_429
	@Transactional
	public boolean requestPhoneChange(Long userId, String newPhone) {
		findUser(userId);
		if (userRepository.existsByPhone(newPhone)) {
			throw new BusinessException(UserErrorCode.DUPLICATE_PHONE).addContext("phone", newPhone);
		}
		if (phoneVerificationCodeRepository.isOnCooldown(newPhone)) {
			throw new BusinessException(UserErrorCode.TOO_MANY_REQUESTS).addContext("phone", newPhone);
		}

		String code = generatePhoneChangeCode();
		phoneVerificationCodeRepository.markRequested(newPhone);
		phoneVerificationCodeRepository.saveCode(newPhone, code);
		try {
			smsTaskPublisher.publishPhoneVerificationSms(newPhone, phoneChangeSmsText(code));
		} catch (RuntimeException e) {
			// worker로 작업을 넘기지 못함. 다시 요청해야 하므로 방금 저장한 인증번호는 지움
			phoneVerificationCodeRepository.deleteCode(newPhone);
			throw e;
		}
		return true;
	}

	// 코드 불일치/만료는 에러 없이 false만 반환함(틀린 코드 기록 같은 부수효과는 남음).
	// 성공하면 phone을 바꾸고 다른 기기 로그인을 모두 끊음(로그인 ID가 바뀌므로 재로그인 필요)
	@Transactional
	public boolean verifyPhoneChange(Long userId, String newPhone, String code) {
		String savedCode = phoneVerificationCodeRepository.findCode(newPhone).orElse(null);
		if (savedCode == null) {
			return false;
		}
		if (!savedCode.equals(code)) {
			phoneVerificationCodeRepository.recordWrongAttempt(newPhone);
			return false;
		}
		phoneVerificationCodeRepository.deleteCode(newPhone);

		User user = findUser(userId);
		user.changePhone(newPhone);
		try {
			// 요청과 확인 사이에 그 번호로 다른 회원이 가입하거나 번호를 바꿨으면 unique 제약 위반
			userRepository.saveAndFlush(user);
		} catch (DataIntegrityViolationException e) {
			throw new BusinessException(UserErrorCode.DUPLICATE_PHONE).addContext("phone", newPhone);
		}
		refreshTokenRepository.deleteAllByUserId(userId);
		return true;
	}

	private static String generatePhoneChangeCode() {
		return "%06d".formatted(RANDOM.nextInt(1_000_000));
	}

	private static String phoneChangeSmsText(String code) {
		return "[모집] 인증번호 [%s]를 입력해주세요. (5분 안에 입력해주세요)".formatted(code);
	}

	// JWT 필터는 DB를 안 보고 토큰 claim만으로 인증하므로, 토큰 발급 이후 상태가 바뀐 회원(잠김/탈퇴)을
	// 걸러내려면 매 요청마다 여기서 다시 확인해야 함 (토큰 재발급 시 AuthService.issueAfterConsume과 동일한 검사)
	private User findUser(Long userId) {
		User user = userRepository.findByIdWithAssociations(userId)
			.orElseThrow(() -> new BusinessException(UserErrorCode.NOT_FOUND));
		if (!user.isActive()) {
			throw new BusinessException(AuthErrorCode.INACTIVE_USER).addContext("userId", userId);
		}
		return user;
	}

	// 다른 purpose로 발급받은 키 재사용을 막음(OrganizationService.updateLogo와 같은 방식). null이면 기존 값 유지, 빈 문자열이면 지움
	private String resolveProfileImageUrl(String inputValue, String current) {
		if (inputValue == null) {
			return current;
		}
		if (inputValue.isBlank()) {
			return null;
		}
		if (!inputValue.startsWith(FilePurpose.PROFILE_IMAGE.keyPrefix() + "/")) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("profileImageUrl", inputValue);
		}
		return inputValue;
	}

	private String resolveOptional(String inputValue, String current) {
		if (inputValue == null) {
			return current;
		}
		return inputValue.isBlank() ? null : inputValue;
	}

	// 학교 메일 인증(SCHOOL_EMAIL, APPROVED)으로 인증한 가장 최근 메일. 미인증이거나 다른 방식으로 인증했으면 null
	private String resolveSchoolEmail(User user) {
		return schoolVerificationRepository
			.findTopByUserAndMethodAndStatusOrderByCreatedAtDesc(user, SchoolVerificationMethod.SCHOOL_EMAIL,
				ReviewStatus.APPROVED)
			.map(SchoolVerification::getEmail)
			.orElse(null);
	}

	private Me toMe(User user) {
		List<Organization> organizations = memberRepository.findByUserId(user.getId()).stream()
			.map(Member::getOrganization)
			.toList();

		return new Me(
			user.getId(),
			user.getPhone(),
			user.getName(),
			user.getAuthority(),
			user.getStatus(),
			user.getLastRole(),
			user.getSchool(),
			resolveSchoolEmail(user),
			user.getProfileImageUrl(),
			user.getDepartment(),
			user.getGrade(),
			user.getContactEmail(),
			user.isMarketingAgreed(),
			user.getTermsAgreedAt(),
			organizations,
			NotificationSettings.from(user),
			user.getCreatedAt()
		);
	}

}
