package com.mozip.domain.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.mozip.domain.auth.dto.ChangePasswordInput;
import com.mozip.domain.auth.dto.SignupRequest;
import com.mozip.domain.auth.exception.AuthErrorCode;
import com.mozip.domain.auth.exception.RefreshTokenConsumedException;
import com.mozip.domain.auth.repository.RefreshTokenRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.service.SchoolVerificationService;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.security.jwt.JwtProperties;
import com.mozip.global.security.jwt.JwtProvider;
import com.mozip.global.security.jwt.RefreshTokenClaims;
import com.mozip.domain.auth.exception.TokenErrorCode;
import org.springframework.test.util.ReflectionTestUtils;

class AuthServiceTest {

	private final UserRepository userRepository = mock(UserRepository.class);
	private final RefreshTokenRepository refreshTokenRepository = mock(RefreshTokenRepository.class);
	private final JwtProvider jwtProvider = mock(JwtProvider.class);
	private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
	private final SchoolVerificationService schoolVerificationService = mock(SchoolVerificationService.class);
	private final PhoneVerificationService phoneVerificationService = mock(PhoneVerificationService.class);
	private final AuthService authService = new AuthService(userRepository, refreshTokenRepository,
		schoolVerificationService, phoneVerificationService, passwordEncoder, jwtProvider,
		new JwtProperties("secret", Duration.ofMinutes(30), Duration.ofDays(14)), Clock.systemDefaultZone());

	private User user;

	@BeforeEach
	void setUp() {
		user = User.create("01000000000", "encoded-current", "테스트", false, LocalDateTime.now());
		ReflectionTestUtils.setField(user, "id", 1L);
		when(userRepository.findById(1L)).thenReturn(Optional.of(user));
	}

	@Test
	@DisplayName("토큰을 소비한 뒤 회원 조회 DB가 실패하면 쿠키를 지우도록 소비 후 예외(500)로 감싼다")
	void databaseFailureAfterConsume() {
		when(jwtProvider.parseRefreshToken(anyString())).thenReturn(new RefreshTokenClaims(1L, "token-id"));
		when(refreshTokenRepository.consume("token-id")).thenReturn(Optional.of(1L));
		when(userRepository.findById(1L)).thenThrow(new DataAccessResourceFailureException("DB 연결 실패"));

		assertThatThrownBy(() -> authService.reissue("refresh-token"))
			.isInstanceOf(RefreshTokenConsumedException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INTERNAL_SERVER_ERROR);
	}

	@Test
	@DisplayName("토큰을 소비하기 전 Redis가 실패하면 소비 후 예외로 감싸지 않는다")
	void storeFailureBeforeConsume() {
		when(jwtProvider.parseRefreshToken(anyString())).thenReturn(new RefreshTokenClaims(1L, "token-id"));
		when(refreshTokenRepository.consume("token-id"))
			.thenThrow(new BusinessException(TokenErrorCode.TOKEN_STORE_UNAVAILABLE));

		assertThatThrownBy(() -> authService.reissue("refresh-token"))
			.isInstanceOf(BusinessException.class)
			.isNotInstanceOf(RefreshTokenConsumedException.class);
	}

	@Test
	@DisplayName("현재 비밀번호가 다르면 AUTH_001을 던지고 비밀번호를 바꾸지 않는다")
	void changePasswordRejectsWrongCurrentPassword() {
		when(passwordEncoder.matches("wrong", "encoded-current")).thenReturn(false);

		assertThatThrownBy(() -> authService.changePassword(1L, new ChangePasswordInput("wrong", "newPass1")))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(AuthErrorCode.INVALID_CREDENTIALS);
		verify(refreshTokenRepository, never()).deleteAllByUserId(1L);
	}

	@Test
	@DisplayName("현재 비밀번호가 맞으면 비밀번호를 바꾸고 이 회원의 refresh token을 모두 지운다")
	void changePasswordSucceeds() {
		when(passwordEncoder.matches("current", "encoded-current")).thenReturn(true);
		when(passwordEncoder.encode("newPass1")).thenReturn("encoded-new");

		authService.changePassword(1L, new ChangePasswordInput("current", "newPass1"));

		assertThat(user.getPassword()).isEqualTo("encoded-new");
		verify(refreshTokenRepository).deleteAllByUserId(1L);
	}

	@Test
	@DisplayName("profileImageUrl이 PROFILE_IMAGE purpose의 fileKey가 아니면 COMMON_400을 던진다")
	void signupRejectsWrongPurposeProfileImageUrl() {
		when(schoolVerificationService.verifyForSignup("student@school.ac.kr")).thenReturn(mock(School.class));

		assertThatThrownBy(() -> authService.signup(signupRequest("org-logo/2026/01/x.png")))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("profileImageUrl이 PROFILE_IMAGE purpose의 fileKey면 그대로 User에 저장된다")
	void signupSavesProfileImageUrl() {
		when(schoolVerificationService.verifyForSignup("student@school.ac.kr")).thenReturn(mock(School.class));

		authService.signup(signupRequest("profile-image/2026/01/x.png"));

		ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
		verify(userRepository).saveAndFlush(captor.capture());
		assertThat(captor.getValue().getProfileImageUrl()).isEqualTo("profile-image/2026/01/x.png");
	}

	@Test
	@DisplayName("profileImageUrl을 보내지 않아도 가입할 수 있다")
	void signupAllowsMissingProfileImageUrl() {
		when(schoolVerificationService.verifyForSignup("student@school.ac.kr")).thenReturn(mock(School.class));

		authService.signup(signupRequest(null));

		ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
		verify(userRepository).saveAndFlush(captor.capture());
		assertThat(captor.getValue().getProfileImageUrl()).isNull();
	}

	private SignupRequest signupRequest(String profileImageUrl) {
		return new SignupRequest("01099999999", "mozip1234", "테스트", true, false, "student@school.ac.kr",
			profileImageUrl);
	}

}
