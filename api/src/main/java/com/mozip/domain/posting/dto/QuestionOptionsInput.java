package com.mozip.domain.posting.dto;

import java.util.List;

import com.mozip.domain.posting.entity.FileType;

import jakarta.validation.constraints.Positive;

public record QuestionOptionsInput(
	List<String> choices,
	List<String> columns,
	@Positive(message = "최대 행 수는 1 이상이어야 해요")
	Integer maxRows,
	@Positive(message = "최대 첨부 개수는 1개 이상이어야 해요")
	Integer maxFiles,
	// FILE_LINK 파일 업로드 받기
	Boolean acceptFile,
	// FILE_LINK URL 링크 받기
	Boolean acceptLink,
	// FILE_LINK 허용 파일 형식
	List<FileType> fileTypes
) {
}
