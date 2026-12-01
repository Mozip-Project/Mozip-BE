package com.mozip.domain.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.repository.AnswerRepository;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.auth.exception.AuthErrorCode;
import com.mozip.domain.auth.repository.RefreshTokenRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.ScrapRepository;
import com.mozip.domain.school.entity.SchoolVerification;
import com.mozip.domain.school.entity.SchoolVerificationMethod;
import com.mozip.domain.school.repository.SchoolVerificationRepository;
import com.mozip.domain.sms.service.SmsTaskPublisher;
import com.mozip.domain.user.dto.Me;
import com.mozip.domain.user.dto.UpdateProfileInput;
import com.mozip.domain.user.entity.Grade;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.entity.UserStatus;
import com.mozip.domain.user.exception.UserErrorCode;
import com.mozip.domain.user.repository.PhoneVerificationCodeRepository;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

class UserServiceTest {

	private final UserRepository userRepository = mock(UserRepository.class);
	private final MemberRepository memberRepository = mock(MemberRepository.class);
	private final ApplicationRepository applicationRepository = mock(ApplicationRepository.class);
	private final AnswerRepository answerRepository = mock(AnswerRepository.class);
	private final ScrapRepository scrapRepository = mock(ScrapRepository.class);
	private final RefreshTokenRepository refreshTokenRepository = mock(RefreshTokenRepository.class);
	private final PhoneVerificationCodeRepository phoneVerificationCodeRepository = mock(
		PhoneVerificationCodeRepository.class);
	private final SmsTaskPublisher smsTaskPublisher = mock(SmsTaskPublisher.class);
	private final SchoolVerificationRepository schoolVerificationRepository = mock(
		SchoolVerificationRepository.class);
	private final UserService userService = new UserService(userRepository, memberRepository, applicationRepository,
		answerRepository, scrapRepository, refreshTokenRepository, phoneVerificationCodeRepository,
		smsTaskPublisher, schoolVerificationRepository);

	private User user;

	@BeforeEach
	void setUp() {
		user = User.create("01000000000", "encoded", "테스트", false, LocalDateTime.now());
		ReflectionTestUtils.setField(user, "id", 1L);
		when(userRepository.findByIdWithAssociations(1L)).thenReturn(Optional.of(user));
		when(memberRepository.findByUserId(1L)).thenReturn(List.of());
		when(applicationRepository.findAllByUserAndStatusOrderByCreatedAtDesc(user, ApplicationStatus.DRAFT))
			.thenReturn(List.of());
		when(applicationRepository.findAllByUserAndStatusOrderByCreatedAtDesc(user, ApplicationStatus.SUBMITTED))
			.thenReturn(List.of());
		when(memberRepository.findAllByUserIdAndLeftAtIsNull(1L)).thenReturn(List.of());
		when(schoolVerificationRepository.findTopByUserAndMethodAndStatusOrderByCreatedAtDesc(any(), any(), any()))
			.thenReturn(Optional.empty());
	}

	@Test
	@DisplayName("존재하지 않는 회원이면 USER_404를 던진다")
	void userNotFound() {
		when(userRepository.findByIdWithAssociations(999L)).thenReturn(Optional.empty());

		assertThatThrownBy(() -> userService.me(999L))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.NOT_FOUND);
	}

	@Test
	@DisplayName("잠기거나 탈퇴한 회원은 me 조회 시 AUTH_005로 막는다")
	void inactiveUserCannotFetchMe() {
		ReflectionTestUtils.setField(user, "status", UserStatus.WITHDRAWN);

		assertThatThrownBy(() -> userService.me(1L))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(AuthErrorCode.INACTIVE_USER);
	}

	@Test
	@DisplayName("me는 소속 단체 목록과 알림 설정을 담아 반환한다")
	void me() {
		Organization organization = organization();
		Member member = Member.create(organization, user, null, MemberRole.OPERATOR);
		when(memberRepository.findByUserId(1L)).thenReturn(List.of(member));
		user.updateNotificationSettings(false, true, false, user.isMarketingAgreed(), LocalDateTime.now());

		Me me = userService.me(1L);

		assertThat(me.id()).isEqualTo(1L);
		assertThat(me.organizations()).containsExactly(organization);
		assertThat(me.notificationSettings().notifyResult()).isFalse();
		assertThat(me.notificationSettings().notifyScrap()).isTrue();
		assertThat(me.notificationSettings().notifyOperator()).isFalse();
	}

	@Test
	@DisplayName("schoolEmail은 학교 메일 인증(SCHOOL_EMAIL, APPROVED) 이력이 있으면 그 메일을 반환한다")
	void meReturnsSchoolEmailWhenVerifiedByEmail() {
		SchoolVerification verification = SchoolVerification.createApprovedEmail(user, null, "user@skku.edu");
		when(schoolVerificationRepository.findTopByUserAndMethodAndStatusOrderByCreatedAtDesc(user,
			SchoolVerificationMethod.SCHOOL_EMAIL, ReviewStatus.APPROVED)).thenReturn(Optional.of(verification));

		Me me = userService.me(1L);

		assertThat(me.schoolEmail()).isEqualTo("user@skku.edu");
	}

	@Test
	@DisplayName("schoolEmail은 학교 메일 인증 이력이 없으면 null이다")
	void meReturnsNullSchoolEmailWhenNotVerified() {
		Me me = userService.me(1L);

		assertThat(me.schoolEmail()).isNull();
	}

	@Test
	@DisplayName("넘기지 않은(null) 필드는 바꾸지 않는다")
	void updateProfileKeepsNullFieldsUnchanged() {
		user.updateProfile("기존이름", "profile-image/2024/01/old.png", "기존학과", Grade.THIRD, "old@test.com");

		Me me = userService.updateProfile(1L, new UpdateProfileInput(null, null, null, null, null));

		assertThat(me.name()).isEqualTo("기존이름");
		assertThat(user.getProfileImageUrl()).isEqualTo("profile-image/2024/01/old.png");
		assertThat(user.getDepartment()).isEqualTo("기존학과");
		assertThat(user.getGrade()).isEqualTo(Grade.THIRD);
		assertThat(user.getContactEmail()).isEqualTo("old@test.com");
	}

	@Test
	@DisplayName("profileImageUrl에 다른 purpose의 fileKey를 보내면 COMMON_400을 던진다")
	void updateProfileRejectsWrongPurposeFileKey() {
		assertThatThrownBy(() -> userService.updateProfile(1L,
			new UpdateProfileInput(null, "org-logo/2024/01/x.png", null, null, null)))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("profileImageUrl/department/contactEmail에 빈 문자열을 보내면 값을 지운다")
	void updateProfileClearsFieldsWithBlankString() {
		user.updateProfile("이름", "profile-image/2024/01/old.png", "학과", Grade.SECOND, "a@test.com");

		userService.updateProfile(1L, new UpdateProfileInput(null, "", "", null, ""));

		assertThat(user.getProfileImageUrl()).isNull();
		assertThat(user.getDepartment()).isNull();
		assertThat(user.getContactEmail()).isNull();
	}

	@Test
	@DisplayName("정상 입력은 이름, 프로필 이미지, 지원자 프로필 항목에 그대로 반영된다")
	void updateProfileAppliesValues() {
		Me me = userService.updateProfile(1L,
			new UpdateProfileInput("새이름", "profile-image/2024/01/new.png", "컴퓨터공학과", Grade.FOURTH, "new@test.com"));

		assertThat(me.name()).isEqualTo("새이름");
		assertThat(me.profileImageUrl()).isEqualTo("profile-image/2024/01/new.png");
		assertThat(me.department()).isEqualTo("컴퓨터공학과");
		assertThat(me.grade()).isEqualTo(Grade.FOURTH);
		assertThat(me.contactEmail()).isEqualTo("new@test.com");
	}

	@Test
	@DisplayName("대표자로 있는 단체가 남아 있으면 USER_409를 던진다")
	void withdrawBlockedWhenRepresentativeOrganizationRemains() {
		when(memberRepository.existsByUserIdAndRoleAndLeftAtIsNull(1L, MemberRole.REPRESENTATIVE)).thenReturn(true);

		assertThatThrownBy(() -> userService.withdraw(1L))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.REPRESENTATIVE_ORGANIZATION_REMAINS);
	}

	@Test
	@DisplayName("탈퇴하면 DRAFT 지원서는 지우고 SUBMITTED 지원서는 취소 표시만 하며, 스크랩 삭제·운영진 소속 해제·"
		+ "상태 변경·refresh token 폐기까지 한다")
	void withdrawSucceeds() {
		when(memberRepository.existsByUserIdAndRoleAndLeftAtIsNull(1L, MemberRole.REPRESENTATIVE)).thenReturn(false);
		Application draft = Application.create(mock(Posting.class), null, user);
		Application submitted = Application.create(mock(Posting.class), null, user);
		submitted.submit("{}", LocalDateTime.now());
		when(applicationRepository.findAllByUserAndStatusOrderByCreatedAtDesc(user, ApplicationStatus.DRAFT))
			.thenReturn(List.of(draft));
		when(applicationRepository.findAllByUserAndStatusOrderByCreatedAtDesc(user, ApplicationStatus.SUBMITTED))
			.thenReturn(List.of(submitted));
		Organization organization = organization();
		Member member = Member.create(organization, user, null, MemberRole.OPERATOR);
		when(memberRepository.findAllByUserIdAndLeftAtIsNull(1L)).thenReturn(List.of(member));

		userService.withdraw(1L);

		verify(answerRepository).deleteAllByApplication(draft);
		verify(applicationRepository).delete(draft);
		assertThat(submitted.getWithdrawnAt()).isNotNull();
		verify(scrapRepository).deleteAllByUser(user);
		assertThat(member.getLeftAt()).isNotNull();
		assertThat(user.getStatus()).isEqualTo(UserStatus.WITHDRAWN);
		verify(refreshTokenRepository).deleteAllByUserId(1L);
	}

	@Test
	@DisplayName("requestPhoneChange는 이미 다른 회원이 쓰는 번호면 USER_001을 던진다")
	void requestPhoneChangeRejectsDuplicatePhone() {
		when(userRepository.existsByPhone("01099999999")).thenReturn(true);

		assertThatThrownBy(() -> userService.requestPhoneChange(1L, "01099999999"))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.DUPLICATE_PHONE);
	}

	@Test
	@DisplayName("requestPhoneChange는 60초 안에 다시 요청하면 USER_429를 던진다")
	void requestPhoneChangeRejectsCooldown() {
		when(phoneVerificationCodeRepository.isOnCooldown("01099999999")).thenReturn(true);

		assertThatThrownBy(() -> userService.requestPhoneChange(1L, "01099999999"))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.TOO_MANY_REQUESTS);
	}

	@Test
	@DisplayName("requestPhoneChange는 인증번호를 저장하고 SMS 발송을 요청한다")
	void requestPhoneChangeSendsSms() {
		boolean result = userService.requestPhoneChange(1L, "01099999999");

		assertThat(result).isTrue();
		verify(phoneVerificationCodeRepository).markRequested("01099999999");
		verify(phoneVerificationCodeRepository).saveCode(eq("01099999999"), any());
		verify(smsTaskPublisher).publishPhoneVerificationSms(eq("01099999999"), any());
	}

	@Test
	@DisplayName("requestPhoneChange는 SMS 발송 작업을 못 올리면 저장한 인증번호를 지우고 예외를 다시 던진다")
	void requestPhoneChangeDeletesCodeWhenSmsPublishFails() {
		doThrow(new RuntimeException("worker 연결 실패")).when(smsTaskPublisher)
			.publishPhoneVerificationSms(eq("01099999999"), any());

		assertThatThrownBy(() -> userService.requestPhoneChange(1L, "01099999999"))
			.isInstanceOf(RuntimeException.class);
		verify(phoneVerificationCodeRepository).deleteCode("01099999999");
	}

	@Test
	@DisplayName("verifyPhoneChange는 요청한 적 없는 번호를 확인하면 에러 없이 false를 반환한다")
	void verifyPhoneChangeReturnsFalseWithoutRequesting() {
		when(phoneVerificationCodeRepository.findCode("01099999999")).thenReturn(Optional.empty());

		assertThat(userService.verifyPhoneChange(1L, "01099999999", "123456")).isFalse();
	}

	@Test
	@DisplayName("verifyPhoneChange는 인증번호가 틀리면 에러 없이 false를 반환하고 틀린 횟수를 기록한다")
	void verifyPhoneChangeReturnsFalseForWrongCode() {
		when(phoneVerificationCodeRepository.findCode("01099999999")).thenReturn(Optional.of("111111"));

		assertThat(userService.verifyPhoneChange(1L, "01099999999", "000000")).isFalse();
		verify(phoneVerificationCodeRepository).recordWrongAttempt("01099999999");
	}

	@Test
	@DisplayName("verifyPhoneChange는 인증번호가 맞으면 phone을 바꾸고 다른 기기 로그인을 모두 끊는다")
	void verifyPhoneChangeSucceeds() {
		when(phoneVerificationCodeRepository.findCode("01099999999")).thenReturn(Optional.of("111111"));

		boolean result = userService.verifyPhoneChange(1L, "01099999999", "111111");

		assertThat(result).isTrue();
		assertThat(user.getPhone()).isEqualTo("01099999999");
		verify(phoneVerificationCodeRepository).deleteCode("01099999999");
		verify(refreshTokenRepository).deleteAllByUserId(1L);
	}

	@Test
	@DisplayName("verifyPhoneChange는 확인 사이에 그 번호를 다른 회원이 먼저 가져갔으면 USER_001을 던진다")
	void verifyPhoneChangeRejectsRaceConditionDuplicate() {
		when(phoneVerificationCodeRepository.findCode("01099999999")).thenReturn(Optional.of("111111"));
		when(userRepository.saveAndFlush(user)).thenThrow(new DataIntegrityViolationException("unique 제약 위반"));

		assertThatThrownBy(() -> userService.verifyPhoneChange(1L, "01099999999", "111111"))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(UserErrorCode.DUPLICATE_PHONE);
	}

	private Organization organization() {
		return Organization.create("테스트 단체", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, null, true,
			null, null);
	}

}
