package com.mozip.domain.user.exception;

import org.springframework.http.HttpStatus;

import com.mozip.global.exception.ErrorCode;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements ErrorCode {

	DUPLICATE_PHONE(HttpStatus.CONFLICT, "USER_001", "이미 가입된 휴대폰 번호입니다."),
	NOT_FOUND(HttpStatus.NOT_FOUND, "USER_404", "회원을 찾을 수 없습니다."),
	// 가입 시 verifyPhone으로 확인하지 않은 번호
	PHONE_NOT_VERIFIED(HttpStatus.FORBIDDEN, "USER_403", "휴대폰 인증이 필요합니다."),
	// withdraw 호출 시 대표자로 있는 단체(leftAt is null)가 남아 있음
	REPRESENTATIVE_ORGANIZATION_REMAINS(HttpStatus.CONFLICT, "USER_409", "대표자로 있는 단체가 있어 탈퇴할 수 없습니다."),
	// requestPhoneVerification을 60초 안에 다시 요청
	TOO_MANY_REQUESTS(HttpStatus.TOO_MANY_REQUESTS, "USER_429", "잠시 후 다시 시도해주세요.");

	private final HttpStatus status;
	private final String code;
	private final String message;

}
