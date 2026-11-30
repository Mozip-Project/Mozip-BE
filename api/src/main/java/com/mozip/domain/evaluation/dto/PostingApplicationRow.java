package com.mozip.domain.evaluation.dto;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.entity.FinalResult;

// application.docResult와 finalResult는 지원자에게 맞춰 발표 전 단계에서 PENDING으로 가려지므로 운영진용 실제 값을 따로 둠
public record PostingApplicationRow(
	Application application,
	DocResult docResult,
	FinalResult finalResult
) {

	public static PostingApplicationRow of(Application application) {
		return new PostingApplicationRow(application, application.getDocResult(), application.getFinalResult());
	}

}
