package com.mozip.domain.evaluation.dto;

import java.util.List;

import com.mozip.domain.evaluation.entity.Opinion;

// submit = false는 자동 저장(DRAFT), true는 저장 버튼(SAVED). 의견, 점수, 길이는 서비스에서 reason과 함께 검사한다
public record InterviewEvaluationInput(
	Opinion opinion,
	String memo,
	List<InterviewScoreInput> scores,
	Boolean submit
) {

	public boolean isSubmit() {
		return Boolean.TRUE.equals(submit);
	}

}
