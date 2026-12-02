package com.mozip.domain.application.dto;

import java.time.LocalDateTime;
import java.util.List;

import com.mozip.domain.user.entity.Grade;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

// department/grade/profileImageFileKey는 전부 통째로 덮어씀 (positionId/answers/availableTimes와 같은 방식).
// null을 보내면 지워짐. 처음 작성할 때 Me 값으로 채우는 건 프론트가 함
public record ApplicationInput(
	// null = 포지션 없는 모집
	Long positionId,
	List<@Valid AnswerInput> answers,
	// 면접 가능 시간 블록의 시작 시각 목록. 면접 없는 공고면 무시
	List<LocalDateTime> availableTimes,
	@Size(max = 100, message = "학과는 100자 이하여야 합니다.")
	String department,
	Grade grade,
	// 파일 업로드 URL 발급(purpose=PROFILE_IMAGE)으로 받은 fileKey
	String profileImageFileKey
) {
}
