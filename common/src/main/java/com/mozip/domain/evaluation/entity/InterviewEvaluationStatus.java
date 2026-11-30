package com.mozip.domain.evaluation.entity;

// 면접 평가 1건의 저장 상태. 서류 평가(DocEvaluationStatus)와 같은 규칙
public enum InterviewEvaluationStatus {

	// 자동 저장만 된 작성 중, 취합에서는 세지 않음
	DRAFT,
	// 저장 버튼으로 제출됨
	SAVED

}
