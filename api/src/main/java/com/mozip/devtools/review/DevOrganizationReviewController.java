package com.mozip.devtools.review;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.mozip.domain.organization.service.OrganizationReviewService;
import com.mozip.domain.user.entity.Authority;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.common.response.ApiResponse;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.security.AuthUser;
import com.mozip.global.security.ConditionalOnAuthBypass;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 인증 우회 환경 전용 단체 심사. 디스코드 버튼은 Interactions 엔드포인트가 하나라 dev 단체를 처리할 수 없어 대신 씀
@Slf4j
@Tag(name = "Dev", description = "[개발용] 인증 우회 환경에서만 열리는 API")
@RestController
@RequestMapping("/api/dev/organizations/{organizationId}")
@RequiredArgsConstructor
@ConditionalOnAuthBypass
public class DevOrganizationReviewController {

	private final OrganizationReviewService reviewService;

	@Operation(summary = "[개발용] 단체 승인", description = "`X-Mock-Role: ADMIN`으로 호출합니다. 심사 중이 아니면 `ORG_409`입니다.")
	@PostMapping("/approve")
	public ApiResponse<ReviewStatus> approve(@PathVariable Long organizationId,
		@AuthenticationPrincipal AuthUser authUser) {
		requireAdmin(authUser);
		ReviewStatus status = reviewService.approve(organizationId).getReviewStatus();
		log.info("[개발용] 단체 승인 처리: organizationId={}, userId={}", organizationId, authUser.userId());
		return ApiResponse.ok(status);
	}

	@Operation(summary = "[개발용] 단체 미승인", description = "`X-Mock-Role: ADMIN`으로 호출합니다. body는 미승인 사유 문자열입니다.")
	@PostMapping("/reject")
	public ApiResponse<ReviewStatus> reject(@PathVariable Long organizationId, @RequestBody String reason,
		@AuthenticationPrincipal AuthUser authUser) {
		requireAdmin(authUser);
		ReviewStatus status = reviewService.reject(organizationId, reason).getReviewStatus();
		log.info("[개발용] 단체 미승인 처리: organizationId={}, userId={}", organizationId, authUser.userId());
		return ApiResponse.ok(status);
	}

	// 우회 환경은 모든 요청을 허용하므로 관리자 목 계정만 심사하게 여기서 막음
	private static void requireAdmin(AuthUser authUser) {
		if (authUser == null || authUser.authority() != Authority.ADMIN) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN);
		}
	}

}
