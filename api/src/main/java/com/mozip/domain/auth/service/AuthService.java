package com.mozip.domain.auth.service;

import java.time.Clock;
import java.time.LocalDateTime;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.auth.dto.ChangePasswordInput;
import com.mozip.domain.auth.dto.LoginRequest;
import com.mozip.domain.auth.dto.LoginResponse;
import com.mozip.domain.auth.dto.SignupRequest;
import com.mozip.domain.auth.dto.SignupResponse;
import com.mozip.domain.auth.exception.AuthErrorCode;
import com.mozip.domain.auth.exception.RefreshTokenConsumedException;
import com.mozip.domain.auth.exception.TokenErrorCode;
import com.mozip.domain.auth.repository.RefreshTokenRepository;
import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.service.SchoolVerificationService;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.exception.UserErrorCode;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.security.jwt.IssuedRefreshToken;
import com.mozip.global.security.jwt.JwtProperties;
import com.mozip.global.security.jwt.JwtProvider;
import com.mozip.global.security.jwt.RefreshTokenClaims;

import lombok.extern.slf4j.Slf4j;

// 로그인, 재발급, 로그아웃은 트랜잭션 없이 실행
// BCrypt 비교(수십~수백 ms) 동안 DB 커넥션을 붙잡지 않도록 하며, JPA 쓰기가 있는 가입만 @Transactional
@Slf4j
@Service
public class AuthService {

	private final UserRepository userRepository;
	private final RefreshTokenRepository refreshTokenRepository;
	private final SchoolVerificationService schoolVerificationService;
	private final PhoneVerificationService phoneVerificationService;
	private final PasswordEncoder passwordEncoder;
	private final JwtProvider jwtProvider;
	private final JwtProperties jwtProperties;

	private final Clock clock;

	// 없는 번호로 로그인해도 비밀번호 비교 수행 (응답 시간으로 가입 여부 추측 방지)
	private final String dummyPasswordHash;

	public AuthService(UserRepository userRepository, RefreshTokenRepository refreshTokenRepository,
		SchoolVerificationService schoolVerificationService, PhoneVerificationService phoneVerificationService,
		PasswordEncoder passwordEncoder, JwtProvider jwtProvider, JwtProperties jwtProperties, Clock clock) {
		this.userRepository = userRepository;
		this.refreshTokenRepository = refreshTokenRepository;
		this.schoolVerificationService = schoolVerificationService;
		this.phoneVerificationService = phoneVerificationService;
		this.passwordEncoder = passwordEncoder;
		this.jwtProvider = jwtProvider;
		this.jwtProperties = jwtProperties;
		this.clock = clock;
		this.dummyPasswordHash = passwordEncoder.encode("dummy-password-for-timing");
	}

	// verifyPhone, verifySchoolEmail로 미리 코드 확인을 끝낸 번호/메일이어야 가입할 수 있음(확인 후 10분 안).
	// 확인 여부는 중복 번호 체크 뒤에 봐서, 번호가 중복이면 confirmed 표시를 쓰지 않고 남겨 둠
	@Transactional
	public SignupResponse signup(SignupRequest request) {
		if (userRepository.existsByPhone(request.phone())) {
			throw new BusinessException(UserErrorCode.DUPLICATE_PHONE);
		}
		phoneVerificationService.verifyForSignup(request.phone());
		School school = schoolVerificationService.verifyForSignup(request.schoolEmail());
		User user = User.create(request.phone(), passwordEncoder.encode(request.password()), request.name(),
			request.marketingAgreed(), LocalDateTime.now(clock), validateProfileImageUrl(request.profileImageUrl()));
		try {
			// 동시 가입으로 unique 제약 위반 시 DUPLICATE_PHONE 응답
			userRepository.saveAndFlush(user);
		} catch (DataIntegrityViolationException e) {
			throw new BusinessException(UserErrorCode.DUPLICATE_PHONE);
		}
		schoolVerificationService.completeSignupVerification(user, school, request.schoolEmail());
		phoneVerificationService.completeSignupVerification(request.phone());
		return new SignupResponse(user.getId());
	}

	public LoginResult login(LoginRequest request) {
		User user = userRepository.findByPhone(request.phone()).orElse(null);
		String passwordHash = user != null ? user.getPassword() : dummyPasswordHash;
		boolean matches = passwordEncoder.matches(request.password(), passwordHash);
		if (user == null || !matches) {
			throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS);
		}
		if (!user.isActive()) {
			throw new BusinessException(AuthErrorCode.INACTIVE_USER).addContext("userId", user.getId());
		}
		return new LoginResult(issueTokens(user), LoginResponse.from(user, accessTokenExpiresIn()));
	}

	// access token 만료 시간, 쿠키 Max-Age와 같은 값
	public long accessTokenExpiresIn() {
		return jwtProperties.accessTokenExpiration().toSeconds();
	}

	// 현재 비밀번호가 다르면 로그인과 같은 코드(AUTH_001)로 응답. 성공하면 다른 기기 로그인을 모두 끊어 재로그인하게 함
	@Transactional
	public void changePassword(Long userId, ChangePasswordInput input) {
		User user = userRepository.findById(userId)
			.orElseThrow(() -> new BusinessException(UserErrorCode.NOT_FOUND).addContext("userId", userId));
		if (!user.isActive()) {
			throw new BusinessException(AuthErrorCode.INACTIVE_USER).addContext("userId", userId);
		}
		if (!passwordEncoder.matches(input.currentPassword(), user.getPassword())) {
			throw new BusinessException(AuthErrorCode.INVALID_CREDENTIALS);
		}
		user.changePassword(passwordEncoder.encode(input.newPassword()));
		refreshTokenRepository.deleteAllByUserId(userId);
	}

	// 사용한 리프레시 토큰은 폐기 후 새로 발급 (RTR)
	public AuthTokens reissue(String refreshToken) {
		if (refreshToken == null) {
			throw new BusinessException(TokenErrorCode.INVALID_REFRESH_TOKEN);
		}
		RefreshTokenClaims claims = jwtProvider.parseRefreshToken(refreshToken);
		Long storedUserId = refreshTokenRepository.consume(claims.tokenId())
			.orElseThrow(() -> rejectMissingToken(claims));
		try {
			return issueAfterConsume(claims, storedUserId);
		} catch (BusinessException e) {
			// 토큰은 이미 폐기됐으므로 실패 원인과 상관없이 쿠키를 지워야 함
			throw new RefreshTokenConsumedException(e);
		} catch (DataAccessException e) {
			// 회원 조회 DB 장애도 마찬가지 (토큰 저장소 장애가 아니므로 AUTH_006이 아닌 500)
			throw new RefreshTokenConsumedException(new BusinessException(CommonErrorCode.INTERNAL_SERVER_ERROR)
				.addContext("cause", e.getClass().getSimpleName()));
		}
	}

	private AuthTokens issueAfterConsume(RefreshTokenClaims claims, Long storedUserId) {
		if (!storedUserId.equals(claims.userId())) {
			throw new BusinessException(TokenErrorCode.INVALID_REFRESH_TOKEN).addContext("userId", claims.userId());
		}
		User user = userRepository.findById(claims.userId())
			.orElseThrow(() -> new BusinessException(TokenErrorCode.INVALID_REFRESH_TOKEN));
		if (!user.isActive()) {
			throw new BusinessException(AuthErrorCode.INACTIVE_USER).addContext("userId", user.getId());
		}
		return issueTokens(user);
	}

	// 서명은 유효한데 저장소에 없는 토큰은 두 경우로 나뉨
	// 방금 소비된 토큰이면 같은 쿠키로 동시에 보낸 중복 요청(탭 여러 개 등)이므로 409만 응답하고 세션은 유지
	// 그 외에는 이미 사용됐거나 폐기된 토큰의 재사용이므로 탈취로 판정
	private BusinessException rejectMissingToken(RefreshTokenClaims claims) {
		if (refreshTokenRepository.wasRecentlyConsumed(claims.tokenId())) {
			return new BusinessException(TokenErrorCode.DUPLICATE_REISSUE).addContext("userId", claims.userId());
		}
		return revokeAllSessions(claims);
	}

	// 그 회원의 모든 기기 세션을 끊어 먼저 재발급받은 쪽(탈취자일 수 있음)도 다시 로그인하게 함
	private BusinessException revokeAllSessions(RefreshTokenClaims claims) {
		refreshTokenRepository.deleteAllByUserId(claims.userId());
		log.warn("리프레시 토큰 재사용 감지로 전체 세션 폐기: userId={}", claims.userId());
		return new BusinessException(TokenErrorCode.INVALID_REFRESH_TOKEN)
			.addContext("userId", claims.userId())
			.addContext("reason", "reused");
	}

	// 토큰이 없거나 잘못돼도 로그아웃은 성공 처리
	// 단 Redis 장애로 토큰을 지우지 못했으면 토큰이 살아 있으므로 503을 그대로 올려 쿠키도 지우지 않게 함
	public void logout(String refreshToken) {
		if (refreshToken == null) {
			return;
		}
		try {
			refreshTokenRepository.delete(jwtProvider.parseRefreshToken(refreshToken).tokenId());
		} catch (BusinessException e) {
			if (e.getErrorCode() == TokenErrorCode.TOKEN_STORE_UNAVAILABLE) {
				throw e;
			}
			// 만료, 위조 등은 쿠키 삭제만 진행
		}
	}

	// null/빈 문자열이면 사진 없이 가입(null). 다른 purpose의 fileKey 재사용은 막음(UserService.resolveProfileImageUrl과 같은 방식)
	private String validateProfileImageUrl(String profileImageUrl) {
		if (profileImageUrl == null || profileImageUrl.isBlank()) {
			return null;
		}
		if (!profileImageUrl.startsWith(FilePurpose.PROFILE_IMAGE.keyPrefix() + "/")) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("profileImageUrl", profileImageUrl);
		}
		return profileImageUrl;
	}

	private AuthTokens issueTokens(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), user.getAuthority());
		IssuedRefreshToken refreshToken = jwtProvider.createRefreshToken(user.getId());
		refreshTokenRepository.save(refreshToken.tokenId(), user.getId(), jwtProperties.refreshTokenExpiration());
		return new AuthTokens(accessToken, refreshToken.token());
	}

}
