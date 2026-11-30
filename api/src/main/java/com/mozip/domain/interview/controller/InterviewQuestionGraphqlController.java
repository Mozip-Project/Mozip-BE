package com.mozip.domain.interview.controller;

import java.security.Principal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.interview.dto.InterviewQuestionInput;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.interview.service.InterviewQuestionService;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.global.security.AuthUser;

import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class InterviewQuestionGraphqlController {

	private final InterviewQuestionService interviewQuestionService;
	private final InterviewQuestionRepository interviewQuestionRepository;
	private final MemberRepository memberRepository;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;

	@MutationMapping
	public List<InterviewQuestion> saveInterviewQuestions(@Argument Long postingId,
		@Argument List<InterviewQuestionInput> questions, @Argument Boolean scorePerQuestion,
		@AuthenticationPrincipal AuthUser authUser) {
		return interviewQuestionService.save(authUser.userId(), postingId, questions, scorePerQuestion);
	}

	// 면접 질문은 공고 단체 운영진에게만 보이고 그 외에는 빈 배열
	@BatchMapping(typeName = "Posting", field = "interviewQuestions")
	public Map<Posting, List<InterviewQuestion>> interviewQuestions(List<Posting> postings, Principal principal) {
		Set<Long> manageable = manageableOrganizationIds(postings, principal);
		List<Posting> visible = postings.stream()
			.filter(posting -> manageable.contains(posting.getOrganization().getId()))
			.toList();
		Map<Long, List<InterviewQuestion>> byPostingId = visible.isEmpty()
			? Map.of()
			: interviewQuestionRepository.findAllByPostingInOrderBySortOrderAscIdAsc(visible).stream()
				.collect(Collectors.groupingBy(question -> question.getPosting().getId()));
		Map<Posting, List<InterviewQuestion>> result = new HashMap<>();
		for (Posting posting : postings) {
			result.put(posting, byPostingId.getOrDefault(posting.getId(), List.of()));
		}
		return result;
	}

	@BatchMapping(typeName = "InterviewQuestion", field = "posting")
	public Map<InterviewQuestion, Posting> posting(List<InterviewQuestion> questions) {
		return attach(questions, question -> question.getPosting().getId(), Posting::getId,
			postingRepository::findAllById);
	}

	// 공통 질문이면 Map에 null이 들어가 null로 응답
	@BatchMapping(typeName = "InterviewQuestion", field = "position")
	public Map<InterviewQuestion, Position> position(List<InterviewQuestion> questions) {
		return attach(questions, question -> question.getPosition() == null ? null : question.getPosition().getId(),
			Position::getId, positionRepository::findAllById);
	}

	private Set<Long> manageableOrganizationIds(List<Posting> postings, Principal principal) {
		Long userId = userId(principal);
		if (userId == null) {
			return Set.of();
		}
		List<Organization> organizations = postings.stream().map(Posting::getOrganization).distinct().toList();
		return Set.copyOf(memberRepository.findOrganizationIdsByUserIdAndOrganizationIn(userId, organizations));
	}

	// 로그인 회원 id, 비로그인이면 null
	private static Long userId(Principal principal) {
		if (principal instanceof Authentication authentication
			&& authentication.getPrincipal() instanceof AuthUser authUser) {
			return authUser.userId();
		}
		return null;
	}

	// 부모가 가진 id로 대상을 한 번에 조회해 붙인다. id가 null인 부모는 null로 둠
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
