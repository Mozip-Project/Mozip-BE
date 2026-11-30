package com.mozip.domain.evaluation.controller;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.dto.DocSummarySort;
import com.mozip.domain.evaluation.dto.FinalResultTab;
import com.mozip.domain.evaluation.dto.InterviewEvaluationInput;
import com.mozip.domain.evaluation.dto.InterviewEvaluationSummaryPage;
import com.mozip.domain.evaluation.entity.InterviewEvaluation;
import com.mozip.domain.evaluation.entity.InterviewScore;
import com.mozip.domain.evaluation.service.InterviewEvaluationService;
import com.mozip.domain.evaluation.service.InterviewEvaluationSummaryService;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.global.security.AuthUser;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class InterviewEvaluationGraphqlController {

	private final InterviewEvaluationService interviewEvaluationService;
	private final InterviewEvaluationSummaryService interviewEvaluationSummaryService;
	private final ApplicationRepository applicationRepository;
	private final MemberRepository memberRepository;
	private final InterviewQuestionRepository interviewQuestionRepository;

	@QueryMapping
	public InterviewEvaluation myInterviewEvaluation(@Argument Long applicationId,
		@AuthenticationPrincipal AuthUser authUser) {
		return interviewEvaluationService.findMyEvaluation(authUser.userId(), applicationId);
	}

	@QueryMapping
	public List<InterviewEvaluation> interviewEvaluations(@Argument Long applicationId,
		@AuthenticationPrincipal AuthUser authUser) {
		return interviewEvaluationService.findEvaluations(authUser.userId(), applicationId);
	}

	@QueryMapping
	public InterviewEvaluationSummaryPage interviewEvaluationSummary(@Argument Long postingId,
		@Argument FinalResultTab tab, @Argument List<Long> positionIds, @Argument String keyword,
		@Argument DocSummarySort sort, @Argument Integer page, @AuthenticationPrincipal AuthUser authUser) {
		return interviewEvaluationSummaryService.findSummary(authUser.userId(), postingId, tab, positionIds, keyword,
			sort, page);
	}

	@MutationMapping
	public InterviewEvaluation saveInterviewEvaluation(@Argument Long applicationId,
		@Argument InterviewEvaluationInput input, @AuthenticationPrincipal AuthUser authUser) {
		return interviewEvaluationService.save(authUser.userId(), applicationId, input);
	}

	@BatchMapping(typeName = "InterviewEvaluation", field = "application")
	public Map<InterviewEvaluation, Application> application(List<InterviewEvaluation> evaluations) {
		return attach(evaluations, evaluation -> evaluation.getApplication().getId(), Application::getId,
			applicationRepository::findAllById);
	}

	// Member의 하위 필드(user, organization, team)는 getter로 읽으므로 한 번에 같이 조회해 둠
	@BatchMapping(typeName = "InterviewEvaluation", field = "member")
	public Map<InterviewEvaluation, Member> member(List<InterviewEvaluation> evaluations) {
		return attach(evaluations, evaluation -> evaluation.getMember().getId(), Member::getId,
			memberRepository::findAllWithUserAndTeamByIdIn);
	}

	// 즉석 질문이거나 질문이 지워졌으면 null
	@BatchMapping(typeName = "InterviewScore", field = "question")
	public Map<InterviewScore, InterviewQuestion> question(List<InterviewScore> scores) {
		return attach(scores, InterviewScore::questionId, InterviewQuestion::getId,
			interviewQuestionRepository::findAllById);
	}

	// 부모가 가진 id로 대상을 한 번에 조회해 붙인다. id가 null이거나 대상이 없으면 null
	private static <T, R> Map<T, R> attach(List<T> parents, Function<T, Long> targetIdGetter,
		Function<R, Long> idGetter, Function<List<Long>, List<R>> fetcher) {
		List<Long> ids = parents.stream().map(targetIdGetter).filter(id -> id != null).distinct().toList();
		Map<Long, R> byId = ids.isEmpty()
			? Map.of()
			: fetcher.apply(ids).stream().collect(Collectors.toMap(idGetter, Function.identity()));
		Map<T, R> result = new HashMap<>();
		for (T parent : parents) {
			Long id = targetIdGetter.apply(parent);
			result.put(parent, id == null ? null : byId.get(id));
		}
		return result;
	}

}
