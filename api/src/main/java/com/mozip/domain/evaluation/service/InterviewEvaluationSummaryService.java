package com.mozip.domain.evaluation.service;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.entity.FinalResult;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.dto.DocSummarySort;
import com.mozip.domain.evaluation.dto.FinalResultTab;
import com.mozip.domain.evaluation.dto.FinalResultTabCounts;
import com.mozip.domain.evaluation.dto.InterviewEvaluationSummaryPage;
import com.mozip.domain.evaluation.dto.InterviewEvaluationSummaryRow;
import com.mozip.domain.evaluation.dto.PositionCount;
import com.mozip.domain.evaluation.entity.InterviewEvaluation;
import com.mozip.domain.evaluation.entity.InterviewEvaluationStatus;
import com.mozip.domain.evaluation.entity.InterviewScore;
import com.mozip.domain.evaluation.repository.InterviewEvaluationRepository;
import com.mozip.domain.evaluation.service.DocEvaluationSummaryCalculator.Applicant;
import com.mozip.domain.evaluation.service.DocEvaluationSummaryCalculator.SavedEvaluation;
import com.mozip.domain.evaluation.service.DocEvaluationSummaryCalculator.Stat;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewApplicant;
import com.mozip.domain.interview.entity.Interviewer;
import com.mozip.domain.interview.exception.InterviewInputReason;
import com.mozip.domain.interview.repository.InterviewApplicantRepository;
import com.mozip.domain.interview.repository.InterviewRepository;
import com.mozip.domain.interview.repository.InterviewerRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 면접 평가 취합 조회. 서류 평가 취합과 같은 계산을 쓰고, 평가해야 하는 인원은 지원자 면접 칸의 면접관 수
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InterviewEvaluationSummaryService {

	public static final int PAGE_SIZE = 10;

	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final ApplicationRepository applicationRepository;
	private final UserRepository userRepository;
	private final InterviewRepository interviewRepository;
	private final InterviewApplicantRepository interviewApplicantRepository;
	private final InterviewerRepository interviewerRepository;
	private final InterviewEvaluationRepository interviewEvaluationRepository;
	private final FinalResultService finalResultService;
	private final OrganizationAccessChecker organizationAccessChecker;

	public InterviewEvaluationSummaryPage findSummary(Long userId, Long postingId, FinalResultTab tab,
		List<Long> positionIds, String keyword, DocSummarySort sort, Integer page) {
		Posting posting = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		requireOperator(userId, posting);
		if (!posting.isHasInterview()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, InterviewInputReason.NO_INTERVIEW)
				.addContext("postingId", postingId);
		}

		int pageNumber = page == null ? 1 : page;
		if (pageNumber < 1) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("page", page);
		}
		List<Position> positions = positionRepository.findAllByPostingOrderBySortOrder(posting);
		Set<Long> positionFilter = toPositionFilter(positions, positionIds, postingId);
		FinalResultTab selectedTab = tab == null ? FinalResultTab.ALL : tab;
		boolean useScore = usesScore(posting);

		List<InterviewEvaluationSummaryRow> allRows = loadRows(posting);
		// 이름 검색과 정렬에 쓰는 회원을 한 번에 불러 둠 (지원서의 user는 LAZY)
		userRepository.findAllById(allRows.stream().map(row -> row.application().getUser().getId()).toList());

		List<InterviewEvaluationSummaryRow> searched = allRows.stream()
			.filter(row -> matchesKeyword(row, keyword))
			.toList();
		List<InterviewEvaluationSummaryRow> positioned = searched.stream()
			.filter(row -> positionFilter.isEmpty() || positionFilter.contains(positionIdOf(row)))
			.toList();
		List<InterviewEvaluationSummaryRow> selected = positioned.stream()
			.filter(row -> selectedTab.matches(row.finalResult()))
			.sorted(comparator(sort == null ? defaultSort(useScore) : sort))
			.toList();

		int totalCount = selected.size();
		int totalPages = (totalCount + PAGE_SIZE - 1) / PAGE_SIZE;
		// page가 아주 커도 넘치지 않게 long으로 계산
		long from = (long)(pageNumber - 1) * PAGE_SIZE;
		List<InterviewEvaluationSummaryRow> rows = from >= totalCount
			? List.of()
			: selected.subList((int)from, (int)Math.min(from + PAGE_SIZE, totalCount));

		return new InterviewEvaluationSummaryPage(rows, totalCount, tabCounts(positioned),
			positionCounts(positions, searched), pageNumber, totalPages, finalResultService.summarize(posting));
	}

	// 서류 합격자 전부를 계산해 한 줄씩 만듦. 순위가 공고 전체 기준이라 필터 전에 다 계산함
	private List<InterviewEvaluationSummaryRow> loadRows(Posting posting) {
		List<Application> applications = applicationRepository
			.findAllByPostingAndStatus(posting, ApplicationStatus.SUBMITTED).stream()
			.filter(application -> application.getDocResult() == DocResult.PASS)
			.toList();
		if (applications.isEmpty()) {
			return List.of();
		}

		List<Interview> interviews = interviewRepository.findAllByPostingOrderByStartAtAscTrackAscIdAsc(posting);
		// 지원서마다 처음 배정된 면접 칸과, 배정된 칸들의 면접관(소속 중인 운영진만)
		Map<Long, Interview> interviewByApplicationId = new HashMap<>();
		Map<Long, Set<Long>> interviewerIdsByApplicationId = new HashMap<>();
		if (!interviews.isEmpty()) {
			Map<Long, Set<Long>> memberIdsByInterviewId = interviewerRepository
				.findAllWithMemberByInterviewIn(interviews).stream()
				.filter(interviewer -> interviewer.getMember().getLeftAt() == null)
				.collect(Collectors.groupingBy(interviewer -> interviewer.getInterview().getId(),
					Collectors.mapping(interviewer -> interviewer.getMember().getId(), Collectors.toSet())));
			Map<Long, Interview> interviewById = interviews.stream()
				.collect(Collectors.toMap(Interview::getId, interview -> interview, (a, b) -> a, LinkedHashMap::new));
			Map<Long, Integer> orderById = new HashMap<>();
			for (int i = 0; i < interviews.size(); i++) {
				orderById.put(interviews.get(i).getId(), i);
			}
			for (InterviewApplicant applicant : interviewApplicantRepository.findAllWithApplicationByInterviewIn(
				interviews)) {
				Long applicationId = applicant.getApplication().getId();
				Long interviewId = applicant.getInterview().getId();
				// interviews가 시작 시각 순이라 그 순서가 앞선 칸을 남김
				interviewByApplicationId.merge(applicationId, interviewById.get(interviewId),
					(kept, found) -> orderById.get(kept.getId()) <= orderById.get(found.getId()) ? kept : found);
				interviewerIdsByApplicationId.computeIfAbsent(applicationId, id -> new HashSet<>())
					.addAll(memberIdsByInterviewId.getOrDefault(interviewId, Set.of()));
			}
		}

		// 그 지원자의 면접관이 저장한 평가만 셈. 칸에서 빠졌거나 단체를 나간 운영진의 평가는 세지 않음
		Map<Long, List<SavedEvaluation>> evaluationsByApplicationId = interviewEvaluationRepository
			.findAllByApplicationInAndStatus(applications, InterviewEvaluationStatus.SAVED).stream()
			.filter(evaluation -> interviewerIdsByApplicationId
				.getOrDefault(evaluation.getApplication().getId(), Set.of())
				.contains(evaluation.getMember().getId()))
			.collect(Collectors.groupingBy(evaluation -> evaluation.getApplication().getId(),
				Collectors.mapping(InterviewEvaluationSummaryService::toSavedEvaluation, Collectors.toList())));

		List<Applicant> applicants = applications.stream()
			.map(application -> new Applicant(application.getId(), application.getSubmittedAt(),
				evaluationsByApplicationId.getOrDefault(application.getId(), List.of())))
			.toList();
		Map<Long, Integer> evaluatorCounts = interviewerIdsByApplicationId.entrySet().stream()
			.collect(Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().size()));
		Map<Long, Stat> stats = DocEvaluationSummaryCalculator.calculate(applicants, evaluatorCounts,
			usesScore(posting));

		List<InterviewEvaluationSummaryRow> rows = new ArrayList<>();
		for (Application application : applications) {
			Stat stat = stats.get(application.getId());
			rows.add(new InterviewEvaluationSummaryRow(application, application.getFinalResult(),
				interviewByApplicationId.get(application.getId()), stat.rank(), stat.averageScore(),
				stat.opinionCounts(), stat.evaluationComplete()));
		}
		return rows;
	}

	// 점수를 남긴 질문만 평균에 넣음 (즉석 질문 점수 포함)
	private static SavedEvaluation toSavedEvaluation(InterviewEvaluation evaluation) {
		return new SavedEvaluation(evaluation.getOpinion(), evaluation.getScores().stream()
			.map(InterviewScore::score)
			.filter(Objects::nonNull)
			.toList());
	}

	private static FinalResultTabCounts tabCounts(List<InterviewEvaluationSummaryRow> rows) {
		return new FinalResultTabCounts(rows.size(), countOf(rows, FinalResult.PASS), countOf(rows, FinalResult.FAIL));
	}

	private static List<PositionCount> positionCounts(List<Position> positions,
		List<InterviewEvaluationSummaryRow> rows) {
		Map<Long, Long> countByPositionId = rows.stream()
			.filter(row -> positionIdOf(row) != null)
			.collect(Collectors.groupingBy(InterviewEvaluationSummaryService::positionIdOf, Collectors.counting()));
		return positions.stream()
			.map(position -> new PositionCount(position,
				countByPositionId.getOrDefault(position.getId(), 0L).intValue()))
			.toList();
	}

	private static int countOf(List<InterviewEvaluationSummaryRow> rows, FinalResult finalResult) {
		return (int)rows.stream().filter(row -> row.finalResult() == finalResult).count();
	}

	private static Long positionIdOf(InterviewEvaluationSummaryRow row) {
		Position position = row.application().getPosition();
		return position == null ? null : position.getId();
	}

	// 지원자 이름에 검색어가 들어 있는지. 검색어가 비면 전부 통과
	private static boolean matchesKeyword(InterviewEvaluationSummaryRow row, String keyword) {
		if (keyword == null || keyword.isBlank()) {
			return true;
		}
		String name = row.application().getUser().getName();
		return name.toLowerCase(Locale.ROOT).contains(keyword.strip().toLowerCase(Locale.ROOT));
	}

	// 비어 있으면 포지션 필터 없음. 이 공고의 포지션이 아닌 id가 섞여 있으면 거부
	private static Set<Long> toPositionFilter(List<Position> positions, List<Long> positionIds, Long postingId) {
		if (positionIds == null || positionIds.isEmpty()) {
			return Set.of();
		}
		Set<Long> validIds = positions.stream().map(Position::getId).collect(Collectors.toSet());
		Set<Long> filter = new HashSet<>(positionIds);
		if (!validIds.containsAll(filter)) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("postingId", postingId)
				.addContext("positionIds", positionIds);
		}
		return filter;
	}

	private static DocSummarySort defaultSort(boolean useScore) {
		return useScore ? DocSummarySort.SCORE_DESC : DocSummarySort.PASS_OPINION_DESC;
	}

	// 값이 같을 때 페이지마다 순서가 흔들리지 않게 마지막은 항상 지원서 id
	private static Comparator<InterviewEvaluationSummaryRow> comparator(DocSummarySort sort) {
		Comparator<InterviewEvaluationSummaryRow> byPassOpinion = Comparator
			.comparing((InterviewEvaluationSummaryRow row) -> row.opinionCounts().pass(), Comparator.reverseOrder())
			.thenComparing(row -> row.application().getSubmittedAt(),
				Comparator.nullsLast(Comparator.naturalOrder()));
		Collator collator = Collator.getInstance(Locale.KOREAN);
		Comparator<InterviewEvaluationSummaryRow> byName = Comparator
			.comparing((InterviewEvaluationSummaryRow row) -> row.application().getUser().getName(), collator);
		Comparator<InterviewEvaluationSummaryRow> primary = switch (sort) {
			case SCORE_DESC -> Comparator
				.comparing(InterviewEvaluationSummaryRow::averageScore,
					Comparator.nullsLast(Comparator.<Double>reverseOrder()))
				.thenComparing(byPassOpinion);
			case SCORE_ASC -> Comparator
				.comparing(InterviewEvaluationSummaryRow::averageScore,
					Comparator.nullsLast(Comparator.<Double>naturalOrder()))
				.thenComparing(byPassOpinion);
			case NAME_ASC -> byName;
			case NAME_DESC -> byName.reversed();
			case PASS_OPINION_DESC -> byPassOpinion;
		};
		return primary.thenComparing(row -> row.application().getId());
	}

	private static boolean usesScore(Posting posting) {
		return Boolean.TRUE.equals(posting.getInterviewScorePerQuestion());
	}

	private void requireOperator(Long userId, Posting posting) {
		Long organizationId = posting.getOrganization().getId();
		if (!organizationAccessChecker.isOperatorOf(userId, organizationId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("organizationId", organizationId);
		}
	}

}
