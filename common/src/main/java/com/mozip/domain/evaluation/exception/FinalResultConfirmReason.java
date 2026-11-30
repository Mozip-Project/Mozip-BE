package com.mozip.domain.evaluation.exception;

// confirmFinalResult의 EVALUATION_422 상황 구분. 여러 개에 걸리면 아래 순서에서 먼저 나오는 것 하나만 내려감
public enum FinalResultConfirmReason {

	// 최종 결과를 고르는 단계가 아님 (FinalResultConflictReason.NOT_RESULT_STAGE와 같은 기준)
	NOT_RESULT_STAGE,
	// 최종 결과를 고르지 않은(PENDING) 서류 합격자가 남아 있음
	RESULT_NOT_SELECTED

}
