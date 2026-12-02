package com.mozip.domain.evaluation.dto;

import java.util.List;

// 포지션 하나의 서류 평가자. 소속 검사는 reason을 알려야 해서 서비스에서 함
public record ReviewerInput(
	// null = 전체 포지션
	Long positionId,
	List<Long> memberIds
) {
}
