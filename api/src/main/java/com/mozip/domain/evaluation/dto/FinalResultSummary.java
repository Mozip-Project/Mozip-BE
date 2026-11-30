package com.mozip.domain.evaluation.dto;

import java.time.LocalDateTime;

// 공고 전체 최종 결과 현황. 대상은 제출된 지원서 중 서류 합격자
public record FinalResultSummary(
	int totalCount,
	int passCount,
	int failCount,
	int pendingCount,
	boolean canConfirm,
	LocalDateTime finalResultConfirmedAt
) {
}
