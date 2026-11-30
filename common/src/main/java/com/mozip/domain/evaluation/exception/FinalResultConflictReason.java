package com.mozip.domain.evaluation.exception;

// setFinalResult의 EVALUATION_409 상황 구분
public enum FinalResultConflictReason {

	// 최종 결과를 고르는 단계가 아님. 면접 공고는 INTERVIEW, 면접 없는 공고는 서류 결과 확정 뒤 DOC_REVIEW 또는 DOC_RESULT_NOTICE
	NOT_RESULT_STAGE,
	// 서류 합격자가 아닌 지원서가 섞여 있음
	NOT_DOC_PASSED

}
