package com.mozip.domain.evaluation.dto;

import java.util.List;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.FinalResult;

public record SetFinalResultPayload(
	List<Application> applications,
	FinalResult finalResult,
	FinalResultSummary summary
) {
}
