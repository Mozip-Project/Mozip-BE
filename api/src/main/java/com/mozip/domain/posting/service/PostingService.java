package com.mozip.domain.posting.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.repository.ReviewerRepository;
import com.mozip.domain.evaluation.service.PostingResultChecker;
import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.exception.OrganizationErrorCode;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.payment.service.SubscriptionService;
import com.mozip.domain.posting.dto.InterviewTimeRangeInput;
import com.mozip.domain.posting.dto.PositionInput;
import com.mozip.domain.posting.dto.PostingCard;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.PostingFilter;
import com.mozip.domain.posting.dto.OrganizationPostings;
import com.mozip.domain.posting.dto.PostingImageInput;
import com.mozip.domain.posting.dto.PostingPage;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.entity.InterviewTimeRange;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingImage;
import com.mozip.domain.posting.entity.PostingSort;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.entity.Question;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.exception.PostingConflictReason;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.InterviewTimeRangeRepository;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingImageRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.PostingSpecifications;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.posting.repository.ReportRepository;
import com.mozip.domain.posting.repository.ScrapRepository;
import com.mozip.global.common.response.FieldErrorResponse;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class PostingService {

	private static final int MAX_IMAGES = 5;
	private static final int MAX_PAGE_SIZE = 50;

	private final PostingRepository postingRepository;
	private final ApplicationRepository applicationRepository;
	private final PositionRepository positionRepository;
	private final QuestionRepository questionRepository;
	private final PostingImageRepository postingImageRepository;
	private final InterviewTimeRangeRepository interviewTimeRangeRepository;
	private final InterviewQuestionRepository interviewQuestionRepository;
	private final ReviewerRepository reviewerRepository;
	private final ScrapRepository scrapRepository;
	private final ReportRepository reportRepository;
	private final TeamRepository teamRepository;
	private final OrganizationAccessChecker organizationAccessChecker;
	private final SubscriptionService subscriptionService;
	private final PostingResultChecker postingResultChecker;
	private final FileService fileService;
	private final Clock clock;

	@Transactional
	public Posting saveDraft(Long userId, Long organizationId, Long postingId, PostingDraftInput input) {
		requireOperator(userId, organizationId);

		Posting posting;
		if (postingId == null) {
			posting = createDraft(organizationId, input);
		} else {
			posting = findById(postingId);
			// 다른 단체 소속 공고를 id만 맞혀서 수정/조회하지 못하게 막음. 403이 아니라 404인 이유는 findDetail과 같음
			// (403을 주면 id를 바꿔가며 불러서 남의 DRAFT가 있는지 알아낼 수 있음)
			if (!posting.getOrganization().getId().equals(organizationId)) {
				throw new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId);
			}
			if (!posting.isDraft()) {
				throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.NOT_DRAFT)
					.addContext("postingId", postingId);
			}
		}

		applyBasicStep(posting, input);
		applyPositionsStep(posting, input);
		applyInterviewStep(posting, input);
		applyQuestionsStep(posting, input);

		return posting;
	}

	@Transactional
	public Posting publish(Long userId, Long postingId) {
		Posting posting = findById(postingId);
		Long organizationId = posting.getOrganization().getId();
		requireOperator(userId, organizationId);

		if (!posting.isDraft()) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.ALREADY_PUBLISHED)
				.addContext("postingId", postingId);
		}
		if (!subscriptionService.hasActivePlan(organizationId)) {
			throw new BusinessException(OrganizationErrorCode.SUBSCRIPTION_REQUIRED)
				.addContext("organizationId", organizationId);
		}
		validateRequiredSteps(posting);

		posting.publishNow(LocalDateTime.now(clock));
		return posting;
	}

	// 게시된(RECRUITING ~ FINAL_RESULT) 공고를 상태는 그대로 두고 수정. savePostingDraft와 달리
	// positions/questions/interviewTimeRanges는 보낸 배열의 sortOrder(시간대는 positionId+date)로 기존 항목과 짝지어
	// 그 자리에서 값만 바꾸고(id 보존, Application.position_id FK가 cascade 없는 RESTRICT라 삭제·재생성하면 깨짐),
	// 짝이 없어진(=삭제된) 기존 항목이 있는데 제출된 지원서가 있으면 POSTING_409(HAS_SUBMITTED_APPLICATIONS) (#156)
	@Transactional
	public Posting updatePosting(Long userId, Long postingId, PostingDraftInput input) {
		Posting posting = findById(postingId);
		requireOperator(userId, posting.getOrganization().getId());

		if (posting.isDraft()) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.NOT_PUBLISHED)
				.addContext("postingId", postingId);
		}
		if (posting.isEnded()) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.POSTING_ENDED)
				.addContext("postingId", postingId);
		}
		if (input.hasInterview() != null && input.hasInterview() != posting.isHasInterview()) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.HAS_INTERVIEW_CHANGED)
				.addContext("postingId", postingId);
		}
		validateScheduleNotInPast(posting, input);

		boolean hasSubmittedApplications = !applicationRepository
			.findAllByPostingAndStatus(posting, ApplicationStatus.SUBMITTED).isEmpty();

		applyBasicStep(posting, input);
		applyPositionsStepForUpdate(posting, input, hasSubmittedApplications);
		applyInterviewStepForUpdate(posting, input, hasSubmittedApplications);
		applyQuestionsStepForUpdate(posting, input, hasSubmittedApplications);

		validateRequiredSteps(posting);
		return posting;
	}

	// "이미 지난 recruitStartAt 변경"과 "recruitEndAt을 지난 시각으로 변경"만 막음. 둘 다 now는 서울 시각 기준
	// (validateRequiredSteps의 모집 종료 검사와 같은 이유)
	private void validateScheduleNotInPast(Posting posting, PostingDraftInput input) {
		LocalDateTime now = LocalDateTime.now(clock);
		if (input.recruitStartAt() != null && posting.getRecruitStartAt() != null
			&& !posting.getRecruitStartAt().isAfter(now) && !input.recruitStartAt().equals(posting.getRecruitStartAt())) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("reason", "이미 지난 모집 시작 시각은 바꿀 수 없어요");
		}
		if (input.recruitEndAt() != null && !input.recruitEndAt().isAfter(now)) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("reason", "모집 종료를 지난 시각으로 바꿀 수 없어요");
		}
	}

	private void applyPositionsStepForUpdate(Posting posting, PostingDraftInput input,
		boolean hasSubmittedApplications) {
		if (!touchesPositionsStep(input)) {
			return;
		}
		boolean noPosition = orElse(input.noPosition(), posting.isNoPosition());
		posting.updatePositionsStep(noPosition);

		List<PositionInput> target = input.positions() != null ? input.positions()
			: (noPosition ? List.of() : null);
		if (target != null) {
			replacePositionsPreservingMatched(posting, target, hasSubmittedApplications);
		}
	}

	// sortOrder로 기존 Position과 짝지어, 짝이 있으면 그 행을 그대로 update, 없으면(새 sortOrder) 새로 만듦.
	// 짝이 없어진(target에서 빠진) 기존 Position은 지우되, 제출된 지원서가 있으면 그 전에 거부함
	private void replacePositionsPreservingMatched(Posting posting, List<PositionInput> targetInputs,
		boolean hasSubmittedApplications) {
		List<Position> current = positionRepository.findAllByPostingOrderBySortOrder(posting);
		Map<Integer, Position> currentBySortOrder = current.stream()
			.collect(Collectors.toMap(Position::getSortOrder, Function.identity()));
		Set<Integer> targetSortOrders = targetInputs.stream().map(PositionInput::sortOrder)
			.collect(Collectors.toSet());

		List<Position> removed = current.stream()
			.filter(p -> !targetSortOrders.contains(p.getSortOrder()))
			.toList();
		if (!removed.isEmpty() && hasSubmittedApplications) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.HAS_SUBMITTED_APPLICATIONS)
				.addContext("postingId", posting.getId())
				.addContext("reason", "포지션 삭제");
		}

		Set<Long> teamIds = targetInputs.stream().map(PositionInput::teamId).filter(Objects::nonNull)
			.collect(Collectors.toSet());
		Map<Long, Team> teams = resolveTeams(posting, teamIds);

		positionRepository.deleteAll(removed);
		List<Position> toCreate = new ArrayList<>();
		for (PositionInput i : targetInputs) {
			Team team = i.teamId() == null ? null : teams.get(i.teamId());
			Position existing = currentBySortOrder.get(i.sortOrder());
			if (existing != null) {
				existing.update(team, i.name(), i.headcount());
			} else {
				toCreate.add(Position.create(posting, team, i.name(), i.headcount(), i.sortOrder()));
			}
		}
		positionRepository.saveAll(toCreate);
	}

	private void applyInterviewStepForUpdate(Posting posting, PostingDraftInput input,
		boolean hasSubmittedApplications) {
		if (!touchesInterviewStep(input)) {
			return;
		}
		boolean hasInterview = orElse(input.hasInterview(), posting.isHasInterview());
		posting.updateInterviewStep(
			hasInterview,
			orElse(input.interviewMinutes(), posting.getInterviewMinutes()),
			orElse(input.breakMinutes(), posting.getBreakMinutes()),
			orElse(input.assignRule(), posting.getAssignRule()),
			orElse(input.maxApplicantsPerInterview(), posting.getMaxApplicantsPerInterview()),
			orElse(input.maxParallelInterviews(), posting.getMaxParallelInterviews()));

		List<InterviewTimeRangeInput> target = input.interviewTimeRanges() != null ? input.interviewTimeRanges()
			: (!hasInterview ? List.of() : null);
		if (target != null) {
			replaceInterviewTimeRangesPreservingMatched(posting, target, hasSubmittedApplications);
		}
	}

	// (positionId, date)로 기존 InterviewTimeRange와 짝지음. 같은 키가 여러 개면(한 날에 같은 포지션 구간이 둘 이상)
	// 순서대로 짝지어 비교함. 짝이 있으면 그 행을 그대로 update(범위가 좁아지면 "축소"), 없으면 새로 만듦.
	// 짝이 없어진(삭제) 기존 항목이나 축소된 항목이 있는데 제출된 지원서가 있으면 거부함
	private void replaceInterviewTimeRangesPreservingMatched(Posting posting,
		List<InterviewTimeRangeInput> targetInputs, boolean hasSubmittedApplications) {
		validateInterviewTimeRanges(targetInputs);
		List<InterviewTimeRange> current = interviewTimeRangeRepository
			.findAllByPostingOrderByDateAscStartTimeAsc(posting);

		Map<String, List<InterviewTimeRange>> currentByKey = current.stream()
			.collect(Collectors.groupingBy(
				r -> rangeKey(r.getPosition() == null ? null : r.getPosition().getId(), r.getDate())));
		Map<String, List<InterviewTimeRangeInput>> targetByKey = targetInputs.stream()
			.collect(Collectors.groupingBy(i -> rangeKey(i.positionId(), i.date())));

		Set<Long> positionIds = targetInputs.stream().map(InterviewTimeRangeInput::positionId)
			.filter(Objects::nonNull).collect(Collectors.toSet());
		Map<Long, Position> positions = resolvePositions(posting, positionIds);

		List<InterviewTimeRange> toDelete = new ArrayList<>();
		List<InterviewTimeRangeInput> toCreateInputs = new ArrayList<>();
		boolean blocked = false;

		Set<String> allKeys = new HashSet<>();
		allKeys.addAll(currentByKey.keySet());
		allKeys.addAll(targetByKey.keySet());
		for (String key : allKeys) {
			List<InterviewTimeRange> currentGroup = currentByKey.getOrDefault(key, List.of());
			List<InterviewTimeRangeInput> targetGroup = targetByKey.getOrDefault(key, List.of());
			int matched = Math.min(currentGroup.size(), targetGroup.size());
			for (int i = 0; i < matched; i++) {
				InterviewTimeRange existing = currentGroup.get(i);
				InterviewTimeRangeInput matchedInput = targetGroup.get(i);
				boolean shrunk = matchedInput.startTime().isAfter(existing.getStartTime())
					|| matchedInput.endTime().isBefore(existing.getEndTime());
				if (shrunk && hasSubmittedApplications) {
					blocked = true;
				}
				Position position = matchedInput.positionId() == null ? null : positions.get(matchedInput.positionId());
				existing.update(position, matchedInput.startTime(), matchedInput.endTime(),
					matchedInput.closedSlots() == null ? List.of() : matchedInput.closedSlots());
			}
			if (currentGroup.size() > matched && hasSubmittedApplications) {
				blocked = true;
			}
			toDelete.addAll(currentGroup.subList(matched, currentGroup.size()));
			toCreateInputs.addAll(targetGroup.subList(matched, targetGroup.size()));
		}

		if (blocked) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.HAS_SUBMITTED_APPLICATIONS)
				.addContext("postingId", posting.getId())
				.addContext("reason", "면접 시간대 삭제 또는 축소");
		}

		interviewTimeRangeRepository.deleteAll(toDelete);
		List<InterviewTimeRange> created = toCreateInputs.stream()
			.map(i -> InterviewTimeRange.create(posting, i.positionId() == null ? null : positions.get(i.positionId()),
				i.date(), i.startTime(), i.endTime(), i.closedSlots() == null ? List.of() : i.closedSlots()))
			.toList();
		interviewTimeRangeRepository.saveAll(created);
	}

	private static String rangeKey(Long positionId, LocalDate date) {
		return positionId + "|" + date;
	}

	private void applyQuestionsStepForUpdate(Posting posting, PostingDraftInput input,
		boolean hasSubmittedApplications) {
		if (!touchesQuestionsStep(input)) {
			return;
		}
		posting.updateQuestionsStep(
			orElse(input.docScorePerQuestion(), Boolean.TRUE.equals(posting.getDocScorePerQuestion())));
		if (input.questions() != null) {
			replaceQuestionsPreservingMatched(posting, input.questions(), hasSubmittedApplications);
		}
	}

	// sortOrder로 기존 Question과 짝지음. 짝이 있고 type이 같으면 그 행을 그대로 update, type이 다르면 지우고 새로 만듦
	// (유형 변경은 update로 표현 안 하고 삭제+추가로 취급). 짝이 없어진(삭제) 기존 항목이나 유형이 바뀐 항목이 있는데
	// 제출된 지원서가 있으면 거부함
	private void replaceQuestionsPreservingMatched(Posting posting, List<QuestionInput> targetInputs,
		boolean hasSubmittedApplications) {
		List<Question> current = questionRepository.findAllByPostingOrderBySortOrder(posting);
		Map<Integer, Question> currentBySortOrder = current.stream()
			.collect(Collectors.toMap(Question::getSortOrder, Function.identity()));
		Map<Integer, QuestionInput> targetBySortOrder = targetInputs.stream()
			.collect(Collectors.toMap(QuestionInput::sortOrder, Function.identity()));

		boolean anyDeleted = currentBySortOrder.keySet().stream()
			.anyMatch(sortOrder -> !targetBySortOrder.containsKey(sortOrder));
		boolean anyTypeChanged = currentBySortOrder.entrySet().stream()
			.anyMatch(e -> targetBySortOrder.containsKey(e.getKey())
				&& targetBySortOrder.get(e.getKey()).type() != e.getValue().getType());
		if ((anyDeleted || anyTypeChanged) && hasSubmittedApplications) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.HAS_SUBMITTED_APPLICATIONS)
				.addContext("postingId", posting.getId())
				.addContext("reason", "문항 삭제 또는 유형 변경");
		}

		List<Question> toDelete = currentBySortOrder.entrySet().stream()
			.filter(e -> !targetBySortOrder.containsKey(e.getKey())
				|| targetBySortOrder.get(e.getKey()).type() != e.getValue().getType())
			.map(Map.Entry::getValue)
			.toList();
		questionRepository.deleteAll(toDelete);

		Set<Long> positionIds = targetInputs.stream().map(QuestionInput::positionId).filter(Objects::nonNull)
			.collect(Collectors.toSet());
		Map<Long, Position> positions = resolvePositions(posting, positionIds);

		List<Question> toCreate = new ArrayList<>();
		for (QuestionInput i : targetInputs) {
			Position position = i.positionId() == null ? null : positions.get(i.positionId());
			List<String> choices = i.options() != null ? i.options().choices() : null;
			List<String> columns = i.options() != null ? i.options().columns() : null;
			Integer maxRows = i.options() != null ? i.options().maxRows() : null;
			Integer maxFiles = i.options() != null ? i.options().maxFiles() : null;
			Question existing = currentBySortOrder.get(i.sortOrder());
			if (existing != null && existing.getType() == i.type()) {
				existing.update(position, i.title(), i.description(), i.required(), i.maxLength(), choices, columns,
					maxRows, maxFiles);
			} else {
				toCreate.add(Question.create(posting, position, i.type(), i.title(), i.description(), i.required(),
					i.maxLength(), choices, columns, maxRows, maxFiles, i.sortOrder()));
			}
		}
		questionRepository.saveAll(toCreate);
	}

	@Transactional
	public Posting advanceStatus(Long userId, Long postingId, PostingStatus to) {
		// 진행 중인 지원서 제출(공유 잠금)이 끝난 뒤에 단계를 바꾸도록 공고 행을 잠그고 읽음
		Posting posting = postingRepository.findByIdWithOrganizationForUpdate(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		requireOperator(userId, posting.getOrganization().getId());

		if (!posting.canAdvanceTo(to)) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.INVALID_STATUS_TRANSITION)
				.addContext("postingId", postingId)
				.addContext("from", posting.getStatus())
				.addContext("to", to);
		}
		if (to == PostingStatus.DOC_RESULT_NOTICE && !postingResultChecker.isDocResultConfirmed(postingId)) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.DOC_RESULT_NOT_CONFIRMED)
				.addContext("postingId", postingId);
		}
		if (to == PostingStatus.FINAL_RESULT && !postingResultChecker.isFinalResultConfirmed(postingId)) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.FINAL_RESULT_NOT_CONFIRMED)
				.addContext("postingId", postingId);
		}

		posting.advanceStatus(to, LocalDateTime.now(clock));
		return posting;
	}

	@Transactional
	public void delete(Long userId, Long postingId) {
		Posting posting = findById(postingId);
		requireOperator(userId, posting.getOrganization().getId());
		if (!posting.isDraft()) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.NOT_DRAFT)
				.addContext("postingId", postingId);
		}

		questionRepository.deleteAllByPosting(posting);
		interviewQuestionRepository.deleteAllByPosting(posting);
		// 게시 뒤 DRAFT로 되돌린 공고에 서류 평가자가 남아 있으면 FK(fk_reviewers_posting_id) 위반으로 500이 남
		reviewerRepository.deleteAllByPosting(posting);
		interviewTimeRangeRepository.deleteAllByPosting(posting);
		positionRepository.deleteAllByPosting(posting);
		postingImageRepository.deleteAllByPosting(posting);
		// DRAFT로 되돌아오기 전에 쌓인 스크랩/신고가 있으면 FK(fk_scraps_posting_id, fk_reports_posting_id) 위반으로 500이 남
		scrapRepository.deleteAllByPosting(posting);
		reportRepository.deleteAllByPosting(posting);
		postingRepository.delete(posting);
	}

	// B가 평가/면접 화면을 열어도 되는 단계인지 확인할 때 쓰는 연결 함수 (A -> B, ab-boundary.md)
	public PostingStatus getPostingStatus(Long postingId) {
		return findById(postingId).getStatus();
	}

	public Posting findDetail(Long postingId, Long requestUserId) {
		Posting posting = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		if (posting.isDraft()) {
			// DRAFT는 그 단체 운영진만 볼 수 있음. 비로그인/다른 회원에게는 있는지조차 안 알려줌
			if (requestUserId == null
				|| !organizationAccessChecker.isOperatorOf(requestUserId, posting.getOrganization().getId())) {
				throw new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId);
			}
		}
		return posting;
	}

	public PostingPage findList(PostingFilter filter, PostingSort sort, int page, int size, Long requestUserId) {
		if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("page", page)
				.addContext("size", size);
		}
		Specification<Posting> spec = Specification.where(PostingSpecifications.statusIn(PostingStatus.RECRUITING));
		if (filter != null) {
			spec = addIfPresent(spec, PostingSpecifications.keyword(filter.keyword()));
			spec = addIfPresent(spec, PostingSpecifications.schoolId(filter.schoolId()));
			spec = addIfPresent(spec, PostingSpecifications.organizationTypes(filter.organizationTypes()));
			spec = addIfPresent(spec, PostingSpecifications.hasInterview(filter.hasInterview()));
			spec = addIfPresent(spec,
				PostingSpecifications.closingSoon(filter.closingSoon(), LocalDateTime.now(clock)));
		}

		PostingSort effectiveSort = sort != null ? sort : PostingSort.LATEST;
		Pageable pageable = PageRequest.of(page, size, effectiveSort.toJpaSort());

		Page<Posting> result = postingRepository.findAll(spec, pageable);
		List<PostingCard> cards = toCards(result.getContent(), requestUserId);
		return new PostingPage(cards, result.getTotalElements(), result.hasNext());
	}

	// 썸네일(대표 이미지, 없으면 첫 번째)/스크랩 수/내 스크랩 여부를 한 번에 조회해서 카드로 묶음
	private List<PostingCard> toCards(List<Posting> postings, Long requestUserId) {
		if (postings.isEmpty()) {
			return List.of();
		}
		Map<Long, String> thumbnailByPostingId = resolveThumbnails(postings);
		Map<Long, Long> scrapCountByPostingId = scrapRepository.findAllByPostingIn(postings).stream()
			.collect(Collectors.groupingBy(scrap -> scrap.getPosting().getId(), Collectors.counting()));
		Set<Long> scrappedPostingIds = requestUserId == null
			? Set.of()
			: scrapRepository.findAllByUser_IdAndPostingIn(requestUserId, postings).stream()
				.map(scrap -> scrap.getPosting().getId())
				.collect(Collectors.toSet());
		return postings.stream()
			.map(posting -> new PostingCard(posting, thumbnailByPostingId.get(posting.getId()),
				scrapCountByPostingId.getOrDefault(posting.getId(), 0L), scrappedPostingIds.contains(posting.getId())))
			.toList();
	}

	private Map<Long, String> resolveThumbnails(List<Posting> postings) {
		Map<Long, List<PostingImage>> imagesByPostingId = postingImageRepository
			.findAllByPostingInOrderBySortOrder(postings).stream()
			.collect(Collectors.groupingBy(image -> image.getPosting().getId()));
		Map<Long, String> thumbnailByPostingId = new HashMap<>();
		for (Posting posting : postings) {
			List<PostingImage> images = imagesByPostingId.getOrDefault(posting.getId(), List.of());
			String thumbnailFileKey = images.stream()
				.filter(PostingImage::isRepresentative)
				.findFirst()
				.or(() -> images.stream().findFirst())
				.map(PostingImage::getUrl)
				.orElse(null);
			thumbnailByPostingId.put(posting.getId(), thumbnailFileKey == null ? null : fileService.presignGet(thumbnailFileKey));
		}
		return thumbnailByPostingId;
	}

	public OrganizationPostings findOrganizationPostings(Long userId, Long organizationId,
		List<PostingStatus> statuses) {
		requireOperator(userId, organizationId);
		Organization organization = organizationAccessChecker.getOrganization(organizationId);
		List<PostingStatus> targetStatuses = statuses != null && !statuses.isEmpty()
			? statuses
			: List.of(PostingStatus.values());
		List<Posting> postings = postingRepository.findAllByOrganizationAndStatusInOrderByCreatedAtDesc(organization,
			targetStatuses);
		return new OrganizationPostings(postings, postings.size());
	}

	private Posting createDraft(Long organizationId, PostingDraftInput input) {
		if (input.title() == null || input.title().isBlank()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("reason", "새 공고는 title이 있어야 합니다");
		}
		Organization organization = organizationAccessChecker.getOrganization(organizationId);
		return postingRepository.save(Posting.create(organization, input.title()));
	}

	private void applyBasicStep(Posting posting, PostingDraftInput input) {
		if (!touchesBasicStep(input)) {
			return;
		}
		String semester = resolve(input.semester(), posting.getSemester());
		String region = resolve(input.region(), posting.getRegion());
		String fee = resolve(input.fee(), posting.getFee());
		String eligibilityNote = resolve(input.eligibilityNote(), posting.getEligibilityNote());
		validateOptionalBasicFieldLengths(semester, region, fee, eligibilityNote);
		posting.updateBasicStep(
			orElse(input.title(), posting.getTitle()),
			orElse(input.content(), posting.getContent()),
			semester,
			region,
			fee,
			orElse(input.allowEnrolled(), posting.isAllowEnrolled()),
			orElse(input.allowOnLeave(), posting.isAllowOnLeave()),
			eligibilityNote,
			resolve(input.activityStartedOn(), posting.getActivityStartedOn()),
			resolve(input.activityEndedOn(), posting.getActivityEndedOn()),
			orElse(input.recruitStartAt(), posting.getRecruitStartAt()),
			orElse(input.recruitEndAt(), posting.getRecruitEndAt()));
		if (input.profilePhotoRequired() != null) {
			posting.changeProfilePhotoRequired(input.profilePhotoRequired());
		}
		if (input.docResultScheduledAt() != null || input.finalResultScheduledAt() != null) {
			posting.changeResultSchedule(
				orElse(input.docResultScheduledAt(), posting.getDocResultScheduledAt()),
				orElse(input.finalResultScheduledAt(), posting.getFinalResultScheduledAt()));
		}
		if (input.images() != null) {
			replaceImages(posting, input.images());
		}
	}

	// semester/region/fee/eligibilityNote는 지울 수 있어야 해서 ArgumentValue로 받다 보니 @Size가 안 걸림.
	// null(지움)은 통과시키고 실제 값이 있을 때만 길이를 봄
	private void validateOptionalBasicFieldLengths(String semester, String region, String fee,
		String eligibilityNote) {
		List<FieldErrorResponse> fieldErrors = new ArrayList<>();
		if (semester != null && semester.length() > 20) {
			fieldErrors.add(new FieldErrorResponse("input.semester", "학기는 20자까지 입력할 수 있어요"));
		}
		if (region != null && region.length() > 100) {
			fieldErrors.add(new FieldErrorResponse("input.region", "지역은 100자까지 입력할 수 있어요"));
		}
		if (fee != null && fee.length() > 50) {
			fieldErrors.add(new FieldErrorResponse("input.fee", "활동비는 50자까지 입력할 수 있어요"));
		}
		if (eligibilityNote != null && eligibilityNote.length() > 200) {
			fieldErrors.add(new FieldErrorResponse("input.eligibilityNote", "지원 자격은 200자까지 입력할 수 있어요"));
		}
		if (!fieldErrors.isEmpty()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).withFieldErrors(fieldErrors);
		}
	}

	private void applyPositionsStep(Posting posting, PostingDraftInput input) {
		if (!touchesPositionsStep(input)) {
			return;
		}
		boolean noPosition = orElse(input.noPosition(), posting.isNoPosition());
		posting.updatePositionsStep(noPosition);
		if (input.positions() != null) {
			replacePositions(posting, input.positions());
		} else if (noPosition) {
			// 포지션 없음으로 바꾸면서 positions를 안 보내도 이전에 저장된 포지션은 지워야 함
			replacePositions(posting, List.of());
		}
	}

	private void applyInterviewStep(Posting posting, PostingDraftInput input) {
		if (!touchesInterviewStep(input)) {
			return;
		}
		boolean hasInterview = orElse(input.hasInterview(), posting.isHasInterview());
		posting.updateInterviewStep(
			hasInterview,
			orElse(input.interviewMinutes(), posting.getInterviewMinutes()),
			orElse(input.breakMinutes(), posting.getBreakMinutes()),
			orElse(input.assignRule(), posting.getAssignRule()),
			orElse(input.maxApplicantsPerInterview(), posting.getMaxApplicantsPerInterview()),
			orElse(input.maxParallelInterviews(), posting.getMaxParallelInterviews()));
		if (input.interviewTimeRanges() != null) {
			replaceInterviewTimeRanges(posting, input.interviewTimeRanges());
		} else if (!hasInterview) {
			// 면접 없음으로 바뀌면서 interviewTimeRanges를 안 보내도 이전에 저장된 시간대는 지워야 함
			replaceInterviewTimeRanges(posting, List.of());
		}
	}

	private void applyQuestionsStep(Posting posting, PostingDraftInput input) {
		if (!touchesQuestionsStep(input)) {
			return;
		}
		posting.updateQuestionsStep(orElse(input.docScorePerQuestion(), Boolean.TRUE.equals(posting.getDocScorePerQuestion())));
		if (input.questions() != null) {
			replaceQuestions(posting, input.questions());
		}
	}

	private void replaceImages(Posting posting, List<PostingImageInput> imageInputs) {
		if (imageInputs.size() > MAX_IMAGES) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("imageCount", imageInputs.size());
		}
		// 대표 지정은 이미지 목록과 같은 요청으로 들어오므로(isRepresentative), id로 따로 가리킬 때 생기던
		// "다시 만들어서 id가 바뀐 이미지를 가리킨다" 문제가 없음. 여러 장에 true를 보내면 어느 것인지 알 수 없어 거부
		long representativeCount = imageInputs.stream().filter(PostingImageInput::isRepresentative).count();
		if (representativeCount > 1) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("reason", "대표 이미지는 한 장만 고를 수 있어요");
		}
		for (PostingImageInput i : imageInputs) {
			// 발급 당시 purpose와 다른 fileKey가 들어오는 것을 막음 (예: 다른 purpose로 발급받은 키 재사용)
			if (!i.fileKey().startsWith(FilePurpose.POSTING_IMAGE.keyPrefix() + "/")) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("fileKey", i.fileKey());
			}
		}
		postingImageRepository.deleteAllByPosting(posting);
		List<PostingImage> images = imageInputs.stream()
			.map(i -> PostingImage.create(posting, i.fileKey(), i.sortOrder(), i.isRepresentative()))
			.toList();
		postingImageRepository.saveAll(images);
	}

	private void replacePositions(Posting posting, List<PositionInput> positionInputs) {
		positionRepository.deleteAllByPosting(posting);
		Set<Long> teamIds = positionInputs.stream()
			.map(PositionInput::teamId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
		Map<Long, Team> teams = resolveTeams(posting, teamIds);
		List<Position> positions = positionInputs.stream()
			.map(i -> Position.create(posting, i.teamId() == null ? null : teams.get(i.teamId()),
				i.name(), i.headcount(), i.sortOrder()))
			.toList();
		positionRepository.saveAll(positions);
	}

	private void replaceQuestions(Posting posting, List<QuestionInput> questionInputs) {
		questionRepository.deleteAllByPosting(posting);
		Set<Long> positionIds = questionInputs.stream()
			.map(QuestionInput::positionId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
		Map<Long, Position> positions = resolvePositions(posting, positionIds);
		List<Question> questions = new ArrayList<>();
		for (QuestionInput i : questionInputs) {
			Position position = i.positionId() == null ? null : positions.get(i.positionId());
			List<String> choices = i.options() != null ? i.options().choices() : null;
			List<String> columns = i.options() != null ? i.options().columns() : null;
			Integer maxRows = i.options() != null ? i.options().maxRows() : null;
			Integer maxFiles = i.options() != null ? i.options().maxFiles() : null;
			Boolean acceptFile = i.options() != null ? i.options().acceptFile() : null;
			Boolean acceptLink = i.options() != null ? i.options().acceptLink() : null;
			List<String> fileTypes = i.options() != null && i.options().fileTypes() != null
				? i.options().fileTypes().stream().map(Enum::name).toList() : null;
			questions.add(Question.create(posting, position, i.type(), i.title(), i.description(), i.required(),
				i.maxLength(), choices, columns, maxRows, maxFiles, acceptFile, acceptLink, fileTypes,
				i.sortOrder()));
		}
		questionRepository.saveAll(questions);
	}

	private void replaceInterviewTimeRanges(Posting posting, List<InterviewTimeRangeInput> rangeInputs) {
		interviewTimeRangeRepository.deleteAllByPosting(posting);
		validateInterviewTimeRanges(rangeInputs);
		Set<Long> positionIds = rangeInputs.stream()
			.map(InterviewTimeRangeInput::positionId)
			.filter(Objects::nonNull)
			.collect(Collectors.toSet());
		Map<Long, Position> positions = resolvePositions(posting, positionIds);
		List<InterviewTimeRange> ranges = new ArrayList<>();
		for (InterviewTimeRangeInput i : rangeInputs) {
			Position position = i.positionId() == null ? null : positions.get(i.positionId());
			List<LocalTime> closedSlots = i.closedSlots() == null ? List.of() : i.closedSlots();
			ranges.add(InterviewTimeRange.create(posting, position, i.date(), i.startTime(), i.endTime(),
				closedSlots));
		}
		interviewTimeRangeRepository.saveAll(ranges);
	}

	// startTime < endTime, 같은 날짜 안에서 구간이 겹치면 COMMON_400. 겹친 구간이 저장되면 B의 타임테이블 계산에서
	// 같은 시각의 면접 칸이 두 번 생김(ab-boundary.md). 동시 진행은 maxParallelInterviews로 표현하므로 구간 자체는 겹칠 이유가 없음
	private void validateInterviewTimeRanges(List<InterviewTimeRangeInput> rangeInputs) {
		for (InterviewTimeRangeInput i : rangeInputs) {
			if (!i.startTime().isBefore(i.endTime())) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("date", i.date());
			}
		}
		Map<LocalDate, List<InterviewTimeRangeInput>> byDate = rangeInputs.stream()
			.collect(Collectors.groupingBy(InterviewTimeRangeInput::date));
		for (List<InterviewTimeRangeInput> sameDate : byDate.values()) {
			List<InterviewTimeRangeInput> sorted = sameDate.stream()
				.sorted(Comparator.comparing(InterviewTimeRangeInput::startTime))
				.toList();
			for (int i = 1; i < sorted.size(); i++) {
				if (sorted.get(i).startTime().isBefore(sorted.get(i - 1).endTime())) {
					throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("date", sorted.get(i).date());
				}
			}
		}
	}

	// teamId가 이 공고의 단체 소속인지 한 번에 확인. 다른 단체 팀 id나 없는 id면 COMMON_400
	private Map<Long, Team> resolveTeams(Posting posting, Set<Long> teamIds) {
		if (teamIds.isEmpty()) {
			return Map.of();
		}
		Map<Long, Team> teams = teamRepository.findAllById(teamIds).stream()
			.filter(team -> team.getOrganization().getId().equals(posting.getOrganization().getId()))
			.collect(Collectors.toMap(Team::getId, Function.identity()));
		if (teams.size() != teamIds.size()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("teamIds", teamIds);
		}
		return teams;
	}

	// positionId가 이 공고에 2단계로 먼저 저장된 포지션인지 한 번에 확인. 다른 공고 포지션 id나 없는 id면 COMMON_400
	private Map<Long, Position> resolvePositions(Posting posting, Set<Long> positionIds) {
		if (positionIds.isEmpty()) {
			return Map.of();
		}
		Map<Long, Position> positions = positionRepository.findAllById(positionIds).stream()
			.filter(position -> position.getPosting().getId().equals(posting.getId()))
			.collect(Collectors.toMap(Position::getId, Function.identity()));
		if (positions.size() != positionIds.size()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("positionIds", positionIds);
		}
		return positions;
	}

	// 필수 단계 누락 검사. 문제 있는 단계를 fieldErrors에 전부 모아서 한 번에 알림
	private void validateRequiredSteps(Posting posting) {
		List<FieldErrorResponse> fieldErrors = new ArrayList<>();
		if (posting.getTitle() == null || posting.getTitle().isBlank() || posting.getContent() == null) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "기본 정보(제목, 본문)를 입력해주세요."));
		}
		// recruitStartAt/recruitEndAt은 LocalDateTimeScalar가 서울 시각으로 저장한 값이라, now도 서울 시각 기준으로 맞춤
		LocalDateTime now = LocalDateTime.now(clock);
		LocalDateTime recruitStartAt = posting.getRecruitStartAt();
		LocalDateTime recruitEndAt = posting.getRecruitEndAt();
		if (recruitStartAt == null || recruitEndAt == null) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "모집 기간을 입력해주세요."));
		} else if (!recruitEndAt.isAfter(recruitStartAt)) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "모집 종료는 시작보다 뒤여야 해요."));
		} else if (!recruitEndAt.isAfter(now)) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "모집 종료가 이미 지났어요."));
		}
		LocalDate activityStartedOn = posting.getActivityStartedOn();
		LocalDate activityEndedOn = posting.getActivityEndedOn();
		if (activityStartedOn != null && activityEndedOn != null && !activityEndedOn.isAfter(activityStartedOn)) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "활동 종료는 시작보다 뒤여야 해요."));
		}
		validateResultSchedule(posting, recruitEndAt, fieldErrors);
		if (!posting.isNoPosition() && positionRepository.findAllByPostingOrderBySortOrder(posting).isEmpty()) {
			fieldErrors.add(new FieldErrorResponse("positionsStep", "모집 포지션을 1개 이상 추가해주세요."));
		}
		List<Question> questions = questionRepository.findAllByPostingOrderBySortOrder(posting);
		if (questions.isEmpty()) {
			fieldErrors.add(new FieldErrorResponse("questionsStep", "지원서 문항을 1개 이상 추가해주세요."));
		}
		validateFileLinkOptions(questions, fieldErrors);
		if (!fieldErrors.isEmpty()) {
			throw new BusinessException(PostingErrorCode.INVALID_INPUT).withFieldErrors(fieldErrors);
		}
	}

	// finalResultScheduledAt은 항상 필수. docResultScheduledAt은 면접 공고만 필수(면접 전에 서류 결과를 먼저 안내해야 해서)이고,
	// 비면접 공고는 선택이지만 넣었으면 순서는 똑같이 지켜야 함. recruitEndAt이 아직 없으면(위에서 이미 걸림) 순서 비교는 건너뜀
	private void validateResultSchedule(Posting posting, LocalDateTime recruitEndAt,
		List<FieldErrorResponse> fieldErrors) {
		LocalDateTime docResultScheduledAt = posting.getDocResultScheduledAt();
		LocalDateTime finalResultScheduledAt = posting.getFinalResultScheduledAt();
		if (finalResultScheduledAt == null) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "최종 결과 발표 예정일을 입력해주세요."));
		} else if (recruitEndAt != null && !finalResultScheduledAt.isAfter(recruitEndAt)) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "최종 결과 발표 예정일은 모집 종료보다 뒤여야 해요."));
		}
		if (posting.isHasInterview() && docResultScheduledAt == null) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "서류 결과 발표 예정일을 입력해주세요."));
			return;
		}
		if (docResultScheduledAt == null) {
			return;
		}
		if (recruitEndAt != null && !docResultScheduledAt.isAfter(recruitEndAt)) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "서류 결과 발표 예정일은 모집 종료보다 뒤여야 해요."));
		} else if (finalResultScheduledAt != null && !finalResultScheduledAt.isAfter(docResultScheduledAt)) {
			fieldErrors.add(new FieldErrorResponse("basicStep", "최종 결과 발표 예정일은 서류 결과 발표 예정일보다 뒤여야 해요."));
		}
	}

	// FILE_LINK 문항은 파일/URL 중 하나는 받아야 하고, 파일을 받으면 허용 형식을 1개 이상 골라야 함
	private void validateFileLinkOptions(List<Question> questions, List<FieldErrorResponse> fieldErrors) {
		for (Question question : questions) {
			if (question.getType() != QuestionType.FILE_LINK) {
				continue;
			}
			boolean acceptFile = Boolean.TRUE.equals(question.getAcceptFile());
			boolean acceptLink = Boolean.TRUE.equals(question.getAcceptLink());
			if (!acceptFile && !acceptLink) {
				fieldErrors.add(new FieldErrorResponse("questionsStep", "파일 또는 URL 중 하나는 받아야 해요."));
			} else if (acceptFile && (question.getFileTypes() == null || question.getFileTypes().isEmpty())) {
				fieldErrors.add(new FieldErrorResponse("questionsStep", "허용할 파일 형식을 1개 이상 골라주세요."));
			}
		}
	}

	private void requireOperator(Long userId, Long organizationId) {
		if (!organizationAccessChecker.isOperatorOf(userId, organizationId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("organizationId", organizationId);
		}
	}

	private Posting findById(Long postingId) {
		return postingRepository.findById(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
	}

	private static boolean touchesBasicStep(PostingDraftInput input) {
		return input.title() != null || input.content() != null || !input.semester().isOmitted()
			|| !input.region().isOmitted() || !input.fee().isOmitted() || input.allowEnrolled() != null
			|| input.allowOnLeave() != null || input.profilePhotoRequired() != null
			|| !input.eligibilityNote().isOmitted()
			|| !input.activityStartedOn().isOmitted() || !input.activityEndedOn().isOmitted()
			|| input.recruitStartAt() != null || input.recruitEndAt() != null || input.images() != null
			|| input.docResultScheduledAt() != null || input.finalResultScheduledAt() != null;
	}

	private static boolean touchesPositionsStep(PostingDraftInput input) {
		return input.noPosition() != null || input.positions() != null;
	}

	private static boolean touchesInterviewStep(PostingDraftInput input) {
		return input.hasInterview() != null
			|| input.interviewMinutes() != null || input.breakMinutes() != null
			|| input.assignRule() != null || input.maxApplicantsPerInterview() != null
			|| input.maxParallelInterviews() != null || input.interviewTimeRanges() != null;
	}

	private static boolean touchesQuestionsStep(PostingDraftInput input) {
		return input.docScorePerQuestion() != null || input.questions() != null;
	}

	private static Specification<Posting> addIfPresent(Specification<Posting> spec, Specification<Posting> toAdd) {
		return toAdd == null ? spec : spec.and(toAdd);
	}

	private static <T> T orElse(T value, T fallback) {
		return value != null ? value : fallback;
	}

	// 필드를 안 보냄(omitted) = 기존 값 유지, null을 보냄 = 지움
	private static <T> T resolve(ArgumentValue<T> value, T fallback) {
		return value.isOmitted() ? fallback : value.value();
	}

}
