package com.mozip.domain.evaluation.dto;

import com.mozip.domain.application.entity.FinalResult;

// 면접 평가 취합 화면의 탭. 최종 결과로 나눔
public enum FinalResultTab {

	// 최종 결과를 고르지 않은(PENDING) 지원자까지 전부
	ALL,
	PASS,
	FAIL;

	public boolean matches(FinalResult finalResult) {
		return switch (this) {
			case ALL -> true;
			case PASS -> finalResult == FinalResult.PASS;
			case FAIL -> finalResult == FinalResult.FAIL;
		};
	}

}
