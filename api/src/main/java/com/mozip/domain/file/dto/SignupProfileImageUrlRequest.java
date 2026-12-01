package com.mozip.domain.file.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

// PresignedUrlRequest와 달리 purpose를 받지 않음. 로그인 없이도 호출되므로 PROFILE_IMAGE로 고정해 다른 purpose 발급을 막음
public record SignupProfileImageUrlRequest(

	@Schema(description = "원본 파일명", example = "profile.png")
	@NotBlank
	@Size(max = 255)
	String fileName,

	@Schema(description = "MIME 타입", example = "image/png")
	@NotBlank
	String contentType,

	@Schema(description = "바이트 크기", example = "482113")
	@NotNull
	@Positive
	Long size

) {
}
