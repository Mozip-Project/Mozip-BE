package com.mozip.domain.file.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record PresignedUrlRequest(

	@Schema(description = "업로드 용도. 포트폴리오 등 지원서 첨부(APPLICATION_ATTACHMENT)는 파일당 최대 20MB, 나머지 용도는 최대 10MB. 허용 형식은 용도별로 다름",
		example = "POSTING_IMAGE")
	@NotNull
	FilePurpose purpose,

	@Schema(description = "원본 파일명", example = "poster.png")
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
