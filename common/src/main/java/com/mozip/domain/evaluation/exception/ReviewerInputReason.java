package com.mozip.domain.evaluation.exception;

// 서류 평가자 지정 입력 위반 (COMMON_400의 reason)
public enum ReviewerInputReason {

	// 아직 게시 전(DRAFT)인 공고
	POSTING_NOT_PUBLISHED,
	// 이 공고의 포지션이 아님
	POSITION_NOT_IN_POSTING,
	// 한 요청에 같은 포지션(전체 포지션 포함)이 두 번 나옴
	POSITION_DUPLICATED,
	// 이 단체에 소속 중인 운영진이 아님
	MEMBER_NOT_IN_ORGANIZATION

}
