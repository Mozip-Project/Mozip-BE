package com.mozip.domain.evaluation.controller;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.evaluation.dto.ReviewerInput;
import com.mozip.domain.evaluation.entity.Reviewer;
import com.mozip.domain.evaluation.service.ReviewerService;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.global.security.AuthUser;

import lombok.RequiredArgsConstructor;

// 서류 평가자 조회와 지정
@Controller
@RequiredArgsConstructor
public class ReviewerGraphqlController {

	private final ReviewerService reviewerService;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final MemberRepository memberRepository;

	@QueryMapping
	public List<Reviewer> reviewers(@Argument Long postingId, @AuthenticationPrincipal AuthUser authUser) {
		return reviewerService.findAll(authUser.userId(), postingId);
	}

	@MutationMapping
	public List<Reviewer> assignReviewers(@Argument Long postingId, @Argument List<ReviewerInput> input,
		@AuthenticationPrincipal AuthUser authUser) {
		return reviewerService.assign(authUser.userId(), postingId, input);
	}

	@BatchMapping(typeName = "Reviewer", field = "posting")
	public Map<Reviewer, Posting> posting(List<Reviewer> reviewers) {
		return attach(reviewers, reviewer -> reviewer.getPosting().getId(), Posting::getId,
			postingRepository::findAllById);
	}

	// 전체 포지션 평가자는 position이 null이라 null 값을 그대로 넣음
	@BatchMapping(typeName = "Reviewer", field = "position")
	public Map<Reviewer, Position> position(List<Reviewer> reviewers) {
		return attach(reviewers, reviewer -> reviewer.getPosition() == null ? null : reviewer.getPosition().getId(),
			Position::getId, positionRepository::findAllById);
	}

	// Member의 하위 필드(user, organization, team)는 getter로 읽으므로 한 번에 같이 조회해 둠
	@BatchMapping(typeName = "Reviewer", field = "member")
	public Map<Reviewer, Member> member(List<Reviewer> reviewers) {
		return attach(reviewers, reviewer -> reviewer.getMember().getId(), Member::getId,
			memberRepository::findAllWithUserAndTeamByIdIn);
	}

	// 부모가 가진 id로 대상을 한 번에 조회해 붙인다. 결과 Map의 키는 GraphQL이 넘긴 부모 객체 그대로 사용
	private static <T, R> Map<T, R> attach(List<T> parents, Function<T, Long> targetIdGetter,
		Function<R, Long> idGetter, Function<List<Long>, List<R>> fetcher) {
		List<Long> ids = parents.stream().map(targetIdGetter).filter(Objects::nonNull).distinct().toList();
		Map<Long, R> byId = ids.isEmpty() ? Map.of()
			: fetcher.apply(ids).stream().collect(Collectors.toMap(idGetter, Function.identity()));
		Map<T, R> result = new HashMap<>();
		for (T parent : parents) {
			Long id = targetIdGetter.apply(parent);
			result.put(parent, id == null ? null : byId.get(id));
		}
		return result;
	}

}
