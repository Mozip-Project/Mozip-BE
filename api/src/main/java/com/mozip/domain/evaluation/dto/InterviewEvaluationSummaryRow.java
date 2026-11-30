package com.mozip.domain.evaluation.dto;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.FinalResult;
import com.mozip.domain.interview.entity.Interview;

// 면접 평가 취합 목록의 지원자 한 줄. finalResult는 Application.finalResult 리졸버가 가리기 전의 실제 값
public record InterviewEvaluationSummaryRow(
	Application application,
	FinalResult finalResult,
	// 배정된 면접 칸, 배정 전이면 null
	Interview interview,
	Integer rank,
	Double averageScore,
	OpinionCounts opinionCounts,
	boolean evaluationComplete
) {
}
