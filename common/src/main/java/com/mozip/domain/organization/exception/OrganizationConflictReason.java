package com.mozip.domain.organization.exception;

// ORG_409의 상황 구분
public enum OrganizationConflictReason {

	// 이미 승인 또는 미승인된 단체를 다시 심사하려 함
	ALREADY_REVIEWED,
	// 미승인되지 않은 단체가 이미 같은 이름을 씀 (앞뒤 공백 제거, 대소문자 무시)
	NAME_DUPLICATED,
	// 미승인되지 않은 단체가 이미 같은 메일을 씀
	EMAIL_ALREADY_USED,
	// 이미 인증을 마친 메일로 인증번호를 다시 확인하려 함
	EMAIL_ALREADY_CONFIRMED,
	// 승인되지 않은 단체의 개설 완료 안내를 확인하려 함
	NOT_APPROVED,
	// 미승인되지 않은 단체를 다시 심사 요청하려 함
	NOT_REJECTED

}
