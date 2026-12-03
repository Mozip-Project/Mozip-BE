package com.mozip.domain.posting.controller;

import java.security.Principal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.graphql.data.method.annotation.Argument;
import org.springframework.graphql.data.method.annotation.BatchMapping;
import org.springframework.graphql.data.method.annotation.MutationMapping;
import org.springframework.graphql.data.method.annotation.QueryMapping;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;

import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.dto.OrganizationPostings;
import com.mozip.domain.posting.dto.PostingCard;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.PostingFilter;
import com.mozip.domain.posting.dto.PostingPage;
import com.mozip.domain.posting.entity.InterviewTimeRange;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingImage;
import com.mozip.domain.posting.entity.PostingSort;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.entity.Question;
import com.mozip.domain.posting.repository.InterviewTimeRangeRepository;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingImageRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.global.security.AuthUser;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@Controller
@RequiredArgsConstructor
public class PostingGraphqlController {

	private final PostingService postingService;
	private final OrganizationRepository organizationRepository;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final QuestionRepository questionRepository;
	private final PostingImageRepository postingImageRepository;
	private final InterviewTimeRangeRepository interviewTimeRangeRepository;
	private final TeamRepository teamRepository;
	private final FileService fileService;
	private final ApplicationRepository applicationRepository;
	private final OrganizationAccessChecker organizationAccessChecker;

	@QueryMapping
	public Posting posting(@Argument Long id, @AuthenticationPrincipal AuthUser authUser) {
		return postingService.findDetail(id, authUser == null ? null : authUser.userId());
	}

	@QueryMapping
	public PostingPage postings(@Argument PostingFilter filter, @Argument PostingSort sort, @Argument int page,
		@Argument int size, @AuthenticationPrincipal AuthUser authUser) {
		return postingService.findList(filter, sort, page, size, authUser == null ? null : authUser.userId());
	}

	@QueryMapping
	public OrganizationPostings organizationPostings(@Argument Long organizationId,
		@Argument List<PostingStatus> status, @AuthenticationPrincipal AuthUser authUser) {
		return postingService.findOrganizationPostings(authUser.userId(), organizationId, status);
	}

	@MutationMapping
	public Posting savePostingDraft(@Argument Long organizationId, @Argument Long id,
		@Argument @Valid PostingDraftInput input, @AuthenticationPrincipal AuthUser authUser) {
		return postingService.saveDraft(authUser.userId(), organizationId, id, input);
	}

	@MutationMapping
	public Posting publishPosting(@Argument Long id, @AuthenticationPrincipal AuthUser authUser) {
		return postingService.publish(authUser.userId(), id);
	}

	@MutationMapping
	public Posting updatePosting(@Argument Long id, @Argument @Valid PostingDraftInput input,
		@AuthenticationPrincipal AuthUser authUser) {
		return postingService.updatePosting(authUser.userId(), id, input);
	}

	@MutationMapping
	public Posting advancePostingStatus(@Argument Long id, @Argument PostingStatus to,
		@AuthenticationPrincipal AuthUser authUser) {
		return postingService.advanceStatus(authUser.userId(), id, to);
	}

	@MutationMapping
	public boolean deletePosting(@Argument Long id, @AuthenticationPrincipal AuthUser authUser) {
		postingService.delete(authUser.userId(), id);
		return true;
	}

	@BatchMapping(typeName = "Posting", field = "organization")
	public Map<Posting, Organization> organization(List<Posting> postings) {
		List<Long> organizationIds = postings.stream()
			.map(posting -> posting.getOrganization().getId())
			.distinct()
			.toList();
		Map<Long, Organization> organizationsById = organizationRepository.findAllById(organizationIds).stream()
			.collect(Collectors.toMap(Organization::getId, Function.identity()));
		return postings.stream()
			.collect(Collectors.toMap(Function.identity(),
				posting -> organizationsById.get(posting.getOrganization().getId())));
	}

	@BatchMapping(typeName = "Posting", field = "positions")
	public Map<Posting, List<Position>> positions(List<Posting> postings) {
		return groupByPosting(postings, positionRepository.findAllByPostingInOrderBySortOrder(postings),
			Position::getPosting);
	}

	@BatchMapping(typeName = "Posting", field = "questions")
	public Map<Posting, List<Question>> questions(List<Posting> postings) {
		return groupByPosting(postings, questionRepository.findAllByPostingInOrderBySortOrder(postings),
			Question::getPosting);
	}

	@BatchMapping(typeName = "Posting", field = "images")
	public Map<Posting, List<PostingImage>> images(List<Posting> postings) {
		return groupByPosting(postings, postingImageRepository.findAllByPostingInOrderBySortOrder(postings),
			PostingImage::getPosting);
	}

	// url 컬럼은 fileKey를 저장하므로 조회마다 presigned GET URL로 변환. 공개 이미지라 Redis에 캐싱된 URL을 재사용함
	@BatchMapping(typeName = "PostingImage", field = "url")
	public Map<PostingImage, String> postingImageUrl(List<PostingImage> images) {
		List<String> fileKeys = images.stream().map(PostingImage::getUrl).filter(Objects::nonNull).toList();
		Map<String, String> urlsByFileKey = fileService.presignPublicGet(fileKeys);
		return images.stream().collect(HashMap::new,
			(map, image) -> map.put(image, urlsByFileKey.get(image.getUrl())), Map::putAll);
	}

	@BatchMapping(typeName = "Posting", field = "interviewTimeRanges")
	public Map<Posting, List<InterviewTimeRange>> interviewTimeRanges(List<Posting> postings) {
		return groupByPosting(postings,
			interviewTimeRangeRepository.findAllByPostingInOrderByDateAscStartTimeAsc(postings),
			InterviewTimeRange::getPosting);
	}

	// 이전 기수 불러오기로 만든 공고의 원본, null이 대부분이라 batch로 안 묶으면 매 posting마다 lazy load
	@BatchMapping(typeName = "Posting", field = "sourcePosting")
	public Map<Posting, Posting> sourcePosting(List<Posting> postings) {
		return groupToOne(postings, Posting::getSourcePosting, Posting::getId, postingRepository::findAllById);
	}

	// 지원한 사람 수. 그 공고 단체 운영진에게만 보이고 그 외에는 null. 운영진 여부는 단체별로 한 번만 확인(N+1 방지)
	@BatchMapping(typeName = "Posting", field = "applicationCount")
	public Map<Posting, Integer> applicationCount(List<Posting> postings, Principal principal) {
		List<Organization> organizations = postings.stream().map(Posting::getOrganization).toList();
		Set<Long> operatorOrganizationIds = organizationAccessChecker.operatorOrganizationIds(userId(principal),
			organizations);
		List<Posting> manageablePostings = postings.stream()
			.filter(posting -> operatorOrganizationIds.contains(posting.getOrganization().getId()))
			.toList();
		Map<Long, Integer> countByPostingId = manageablePostings.isEmpty() ? Map.of()
			: applicationRepository.countDistinctApplicantsByPostingIn(manageablePostings).stream()
				.collect(Collectors.toMap(row -> (Long)row[0], row -> ((Long)row[1]).intValue()));
		Map<Posting, Integer> result = new HashMap<>();
		for (Posting posting : manageablePostings) {
			result.put(posting, countByPostingId.getOrDefault(posting.getId(), 0));
		}
		return result;
	}

	// 로그인 회원 id, 비로그인이면 null
	private static Long userId(Principal principal) {
		if (principal instanceof Authentication authentication
			&& authentication.getPrincipal() instanceof AuthUser authUser) {
			return authUser.userId();
		}
		return null;
	}

	// PostingCard는 카드 조립 시점에 만든 DTO라 안에 든 Posting으로 기존 배치 매핑을 그대로 재사용
	@BatchMapping(typeName = "PostingCard", field = "organization")
	public Map<PostingCard, Organization> cardOrganization(List<PostingCard> cards) {
		Map<Posting, Organization> organizationByPosting = organization(cards.stream().map(PostingCard::posting).toList());
		return cards.stream()
			.collect(Collectors.toMap(Function.identity(), card -> organizationByPosting.get(card.posting())));
	}

	@BatchMapping(typeName = "PostingCard", field = "positions")
	public Map<PostingCard, List<Position>> cardPositions(List<PostingCard> cards) {
		Map<Posting, List<Position>> positionsByPosting = positions(cards.stream().map(PostingCard::posting).toList());
		return cards.stream()
			.collect(Collectors.toMap(Function.identity(), card -> positionsByPosting.get(card.posting())));
	}

	@BatchMapping(typeName = "Position", field = "posting")
	public Map<Position, Posting> positionPosting(List<Position> positions) {
		return groupToOne(positions, Position::getPosting, Posting::getId, postingRepository::findAllById);
	}

	@BatchMapping(typeName = "Question", field = "posting")
	public Map<Question, Posting> questionPosting(List<Question> questions) {
		return groupToOne(questions, Question::getPosting, Posting::getId, postingRepository::findAllById);
	}

	@BatchMapping(typeName = "Position", field = "team")
	public Map<Position, Team> team(List<Position> positions) {
		return groupToOne(positions, Position::getTeam, Team::getId, teamRepository::findAllById);
	}

	@BatchMapping(typeName = "Question", field = "position")
	public Map<Question, Position> questionPosition(List<Question> questions) {
		return groupToOne(questions, Question::getPosition, Position::getId, positionRepository::findAllById);
	}

	@BatchMapping(typeName = "InterviewTimeRange", field = "position")
	public Map<InterviewTimeRange, Position> interviewTimeRangePosition(List<InterviewTimeRange> ranges) {
		return groupToOne(ranges, InterviewTimeRange::getPosition, Position::getId, positionRepository::findAllById);
	}

	// 조회된 자식의 posting은 프록시일 수 있기 때문에 id로 묶어서, 결과 Map의 키는 GraphQL이 넘긴 부모 객체 그대로 사용
	private <T> Map<Posting, List<T>> groupByPosting(List<Posting> postings, List<T> children,
		Function<T, Posting> parentGetter) {
		Map<Long, List<T>> childrenByPostingId = children.stream()
			.collect(Collectors.groupingBy(child -> parentGetter.apply(child).getId()));
		return postings.stream()
			.collect(Collectors.toMap(Function.identity(),
				posting -> childrenByPostingId.getOrDefault(posting.getId(), List.of())));
	}

	// null = 비공개/공통인 to-one 연관이라 Collectors.toMap 대신 직접 채워 넣음 (toMap은 값이 null이면 NPE)
	private <T, R> Map<T, R> groupToOne(List<T> items, Function<T, R> refGetter, Function<R, Long> idGetter,
		Function<List<Long>, List<R>> fetcher) {
		List<Long> ids = items.stream()
			.map(refGetter)
			.filter(Objects::nonNull)
			.map(idGetter)
			.distinct()
			.toList();
		Map<Long, R> byId = fetcher.apply(ids).stream()
			.collect(Collectors.toMap(idGetter, Function.identity()));
		Map<T, R> result = new HashMap<>();
		for (T item : items) {
			R ref = refGetter.apply(item);
			result.put(item, ref == null ? null : byId.get(idGetter.apply(ref)));
		}
		return result;
	}

}
