package com.mozip.domain.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

// null인 필드는 바꾸지 않는다(UserService.updateProfile). profileImageUrl/department/contactEmail은
// 빈 문자열을 보내면 값을 지운다(각각 기본 아바타, 미입력 상태로 초기화). grade는 Integer라 지우는 입력은 없음
public record UpdateProfileInput(

	@Size(min = 1, max = 50, message = "이름은 1자 이상 50자 이하여야 합니다.")
	String name,

	@Size(max = 500, message = "fileKey는 500자 이하여야 합니다.")
	String profileImageUrl,

	@Size(max = 100, message = "학과는 100자 이하여야 합니다.")
	String department,

	@Positive(message = "학년은 1 이상이어야 합니다.")
	Integer grade,

	@Email(message = "올바른 이메일 주소를 입력해 주세요") @Size(max = 100, message = "연락용 메일은 100자 이하여야 합니다.")
	String contactEmail

) {
}
