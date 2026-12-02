package com.mozip.domain.organization.exception;

// 단체 생성/프로필 수정 입력의 필드 간 규칙 위반, COMMON_400의 reason으로 응답
public enum OrganizationInputReason {
	// 학생회가 아닌데 세부 구분을 넣음 (학생회는 넣어도 되고 비워도 됨)
	COUNCIL_LEVEL_NOT_ALLOWED,
	SCHOOL_REQUIRED,
	SCHOOL_NOT_ALLOWED,
	SCHOOL_NOT_FOUND,
	// 학생회가 아닌 단체는 활동 분야 1개 이상, 학생회는 활동 분야 없음
	FIELDS_REQUIRED,
	FIELDS_NOT_ALLOWED,
	// http, https가 아니거나 500자를 넘거나 호스트가 없는 링크
	LINK_URL_INVALID,
	// 단체 메일 형식이 아니거나 255자를 넘음
	EMAIL_INVALID,
	// 단체 메일 인증을 마치지 않았거나 인증한 지 10분이 지남
	EMAIL_NOT_VERIFIED
}
