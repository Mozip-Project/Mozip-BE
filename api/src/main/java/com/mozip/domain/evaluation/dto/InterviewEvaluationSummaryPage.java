package com.mozip.domain.evaluation.dto;

import java.util.List;

public record InterviewEvaluationSummaryPage(
	List<InterviewEvaluationSummaryRow> rows,
	int totalCount,
	FinalResultTabCounts tabCounts,
	List<PositionCount> positionCounts,
	int page,
	int totalPages,
	FinalResultSummary summary
) {
}
