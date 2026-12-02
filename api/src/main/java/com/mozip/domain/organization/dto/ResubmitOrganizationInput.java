package com.mozip.domain.organization.dto;

import com.mozip.domain.organization.entity.CouncilLevel;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 미승인된 단체의 등록 정보를 고쳐 다시 심사 요청. 팀 사용 여부(noTeam)는 바꾸지 않음
public record ResubmitOrganizationInput(
	@NotBlank(message = "단체 이름은 필수입니다.") @Size(max = 50, message = "단체 이름은 50자 이하여야 합니다.") String name,
	@NotNull(message = "단체 종류는 필수입니다.") OrganizationType type,
	CouncilLevel councilLevel,
	@NotNull(message = "교내/연합 구분은 필수입니다.") OrganizationScope scope,
	Long schoolId,
	@Size(max = 500, message = "증빙 링크는 500자 이하여야 합니다.")
	@Pattern(regexp = "(?i)^https?://\\S+$", message = "증빙 링크는 http 또는 https 주소여야 합니다.") String proofLink,
	// 파일 업로드 URL 발급(POST /api/files/presigned-url, purpose=ORG_PROOF)으로 받은 fileKey. 접두사와 S3 존재 확인은 서비스에서 함
	@Size(max = 500, message = "증빙 파일 키는 500자 이하여야 합니다.") String proofFileKey,
	// 지금 저장된 단체 메일과 같으면 다시 인증하지 않음
	@NotBlank(message = "단체 메일은 필수입니다.") @Email(message = "올바른 이메일 주소를 입력해 주세요")
	@Size(max = 255, message = "이메일은 255자 이하여야 합니다.") String email
) implements OrganizationRegistration {
}
