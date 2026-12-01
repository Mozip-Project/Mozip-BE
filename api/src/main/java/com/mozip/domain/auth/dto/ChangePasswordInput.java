package com.mozip.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record ChangePasswordInput(

	@NotBlank
	String currentPassword,

	// 회원가입(SignupRequest.password)과 같은 규칙
	@NotBlank
	@Size(min = 8, max = 64, message = "비밀번호는 8자 이상 64자 이하여야 합니다.")
	@Pattern(regexp = "^(?=.*[A-Za-z])(?=.*\\d)[\\x20-\\x7E]+$",
		message = "비밀번호는 영문과 숫자를 포함해야 하며 영문, 숫자, 특수문자만 사용할 수 있습니다.")
	String newPassword

) {
}
