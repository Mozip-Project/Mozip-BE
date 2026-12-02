package com.mozip.domain.organization.dto;

import com.mozip.domain.organization.entity.CouncilLevel;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;

// 단체 생성과 미승인 후 재등록이 같이 검사하는 등록 정보
public interface OrganizationRegistration {

	String name();

	OrganizationType type();

	CouncilLevel councilLevel();

	OrganizationScope scope();

	Long schoolId();

	String email();

	String proofLink();

	// 파일 업로드 URL 발급(POST /api/files/presigned-url, purpose=ORG_PROOF)으로 받은 fileKey
	String proofFileKey();

}
