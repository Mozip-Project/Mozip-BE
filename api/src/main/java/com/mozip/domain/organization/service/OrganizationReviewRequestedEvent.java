package com.mozip.domain.organization.service;

import com.mozip.domain.organization.entity.CouncilLevel;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;

// 단체 생성이나 미승인 후 재등록 이벤트, 커밋 후 리스너가 DB를 다시 읽지 않도록 심사에 필요한 값을 담아 발행
// previousRejectReason은 재등록일 때만 값이 있음
public record OrganizationReviewRequestedEvent(
	Long organizationId,
	String name,
	OrganizationType type,
	CouncilLevel councilLevel,
	OrganizationScope scope,
	String schoolName,
	Long representativeUserId,
	String representativeName,
	String email,
	String proofLink,
	// 레거시 (fileKey 없는 예전 데이터만 값이 있음)
	String proofFileUrl,
	// S3 fileKey. 있으면 디스코드 메시지에 URL을 그대로 싣지 않고 버튼으로 매번 새 presigned URL을 보여줌
	String proofFileKey,
	String previousRejectReason
) {

	public boolean isResubmission() {
		return previousRejectReason != null;
	}

}
