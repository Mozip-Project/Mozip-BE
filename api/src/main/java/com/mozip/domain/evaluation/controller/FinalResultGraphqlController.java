package com.mozip.domain.evaluation.controller;

import java.util.List;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.graphql.data.method.annotation.SchemaMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.application.entity.FinalResult;
import com.mozip.domain.evaluation.dto.ConfirmFinalResultPayload;
import com.mozip.domain.evaluation.dto.DocEvaluationSummaryRow;
import com.mozip.domain.evaluation.dto.FinalResultSummary;
import com.mozip.domain.evaluation.dto.SetFinalResultPayload;
import com.mozip.domain.evaluation.service.FinalResultService;
import com.mozip.global.security.AuthUser;

import lombok.RequiredArgsConstructor;

// 최종 결과 현황 조회와 지정, 확정
@Controller
@RequiredArgsConstructor
public class FinalResultGraphqlController {

	private final FinalResultService finalResultService;

	@QueryMapping
	public FinalResultSummary finalResultSummary(@Argument Long postingId,
		@AuthenticationPrincipal AuthUser authUser) {
		return finalResultService.findSummary(authUser.userId(), postingId);
	}

	@MutationMapping
	public SetFinalResultPayload setFinalResult(@Argument List<Long> applicationIds, @Argument FinalResult result,
		@AuthenticationPrincipal AuthUser authUser) {
		return finalResultService.setFinalResult(authUser.userId(), applicationIds, result);
	}

	@MutationMapping
	public ConfirmFinalResultPayload confirmFinalResult(@Argument Long postingId,
		@AuthenticationPrincipal AuthUser authUser) {
		return finalResultService.confirmFinalResult(authUser.userId(), postingId);
	}

	// 취합 화면은 운영진만 보므로 지원자에게 가려지는 application.finalResult 대신 실제 값을 내려 줌.
	// 면접 없는 공고는 이 화면에서 최종 결과를 고름
	@SchemaMapping(typeName = "DocEvaluationSummaryRow", field = "finalResult")
	public FinalResult finalResult(DocEvaluationSummaryRow row) {
		return row.application().getFinalResult();
	}

}
