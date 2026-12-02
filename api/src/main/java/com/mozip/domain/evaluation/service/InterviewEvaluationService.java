package com.mozip.domain.evaluation.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.dto.InterviewEvaluationInput;
import com.mozip.domain.evaluation.dto.InterviewScoreInput;
import com.mozip.domain.evaluation.entity.InterviewEvaluation;
import com.mozip.domain.evaluation.entity.InterviewEvaluationStatus;
import com.mozip.domain.evaluation.entity.InterviewScore;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.evaluation.exception.InterviewEvaluationInputReason;
import com.mozip.domain.evaluation.repository.InterviewEvaluationRepository;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.exception.InterviewInputReason;
import com.mozip.domain.interview.repository.InterviewApplicantRepository;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.interview.repository.InterviewerRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 면접 평가 조회와 작성. 작성은 그 지원자 면접 칸에 들어간 면접관만, 조회는 공고 단체 운영진이면 누구나
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InterviewEvaluationService {

	private final InterviewEvaluationRepository interviewEvaluationRepository;
	private final ApplicationRepository applicationRepository;
	private final PostingRepository postingRepository;
	private final MemberRepository memberRepository;
	private final InterviewApplicantRepository interviewApplicantRepository;
	private final InterviewerRepository interviewerRepository;
	private final InterviewQuestionRepository interviewQuestionRepository;
	private final OrganizationAccessChecker organizationAccessChecker;

	// 아직 평가를 시작하지 않았으면 null
	public InterviewEvaluation findMyEvaluation(Long userId, Long applicationId) {
		Application application = getSubmittedApplication(applicationId);
		requireOperator(userId, application.getPosting().getOrganization().getId());
		return interviewEvaluationRepository.findByApplicationIdAndUserId(applicationId, userId).orElse(null);
	}

	// 지원서 한 건에 면접관들이 저장한 평가. 작성 중(DRAFT)인 평가는 본인만 보는 값이라 뺌
	// 취합(InterviewEvaluationSummaryService)과 같게 지금 그 칸의 면접관이면서 단체에 남아 있는 운영진 평가만 보여 줌
	public List<InterviewEvaluation> findEvaluations(Long userId, Long applicationId) {
		Application application = getSubmittedApplication(applicationId);
		requireOperator(userId, application.getPosting().getOrganization().getId());
		Set<Long> interviewerIds = interviewerMemberIds(application);
		return interviewEvaluationRepository
			.findAllWithMemberByApplicationAndStatus(application, InterviewEvaluationStatus.SAVED).stream()
			.filter(evaluation -> evaluation.getMember().getLeftAt() == null)
			.filter(evaluation -> interviewerIds.contains(evaluation.getMember().getId()))
			.toList();
	}

	// submit = false는 자동 저장(DRAFT), true는 저장 버튼(SAVED). 보낸 값으로 전체를 덮어쓴다
	@Transactional
	public InterviewEvaluation save(Long userId, Long applicationId, InterviewEvaluationInput input) {
		Application application = getSubmittedApplication(applicationId);
		// 최종 결과 확정(FinalResultService)과 같은 공고 행을 잠가, 확정된 뒤에 평가가 바뀌지 않게 함
		Posting posting = postingRepository.findByIdWithOrganizationForUpdate(application.getPosting().getId())
			.orElseThrow(() -> applicationNotFound(applicationId));
		Long organizationId = posting.getOrganization().getId();
		requireOperator(userId, organizationId);
		if (!posting.isHasInterview()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, InterviewInputReason.NO_INTERVIEW)
				.addContext("postingId", posting.getId());
		}
		if (posting.isFinalResultConfirmed()) {
			throw new BusinessException(EvaluationErrorCode.RESULT_CONFIRMED).addContext("postingId", posting.getId());
		}

		// 자동 저장과 저장 버튼이 겹치면 둘 다 새 행을 만들려다 unique 제약에 걸리므로 운영진 행을 잠가 순서대로 처리
		Member member = memberRepository.findForUpdateByOrganizationIdAndUserId(organizationId, userId)
			.orElseThrow(() -> forbidden(userId, organizationId));
		if (!interviewerMemberIds(application).contains(member.getId())) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("applicationId", application.getId())
				.addContext("memberId", member.getId());
		}

		InterviewEvaluation evaluation = interviewEvaluationRepository
			.findByApplicationIdAndMemberId(application.getId(), member.getId())
			.orElse(null);
		// 한 번 저장(SAVED)한 평가는 자동 저장이어도 저장 버튼과 같이 검사하고 SAVED로 남김
		// 의견이나 필수 점수가 빠진 SAVED 평가가 취합에 섞이지 않게 하려는 것
		boolean submit = input.isSubmit() || (evaluation != null && evaluation.isSaved());
		List<InterviewScore> scores = validate(application, posting, input, submit);

		if (evaluation == null) {
			evaluation = interviewEvaluationRepository.save(InterviewEvaluation.create(application, member));
		}
		if (submit) {
			evaluation.submit(input.opinion(), scores, input.memo(), LocalDateTime.now());
		} else {
			evaluation.saveDraft(input.opinion(), scores, input.memo());
		}
		// 응답의 updatedAt에 방금 저장한 값이 반영되도록 먼저 내보냄
		interviewEvaluationRepository.flush();
		return evaluation;
	}

	// 지원자가 배정된 면접 칸들의 면접관 Member id. 면접 칸에 배정되지 않은 지원자는 빈 집합
	private Set<Long> interviewerMemberIds(Application application) {
		List<Interview> interviews = interviewApplicantRepository.findInterviewsByApplication(application);
		if (interviews.isEmpty()) {
			return Set.of();
		}
		return interviewerRepository.findAllWithMemberByInterviewIn(interviews).stream()
			.map(interviewer -> interviewer.getMember().getId())
			.collect(Collectors.toSet());
	}

	// 저장할 점수 목록을 돌려준다. 질문별 점수를 안 쓰는 공고면 점수만 지우고 질문별 메모는 남긴다
	private List<InterviewScore> validate(Application application, Posting posting, InterviewEvaluationInput input,
		boolean submit) {
		if (input.memo() != null && input.memo().length() > InterviewEvaluation.MEMO_MAX_LENGTH) {
			throw invalid(InterviewEvaluationInputReason.MEMO_TOO_LONG).addContext("memoLength", input.memo().length());
		}
		if (submit && input.opinion() == null) {
			throw invalid(InterviewEvaluationInputReason.OPINION_REQUIRED);
		}

		boolean useScore = Boolean.TRUE.equals(posting.getInterviewScorePerQuestion());
		List<InterviewQuestion> questions = interviewQuestionRepository.findAllByPostingOrderBySortOrderAscIdAsc(posting);
		Set<Long> questionIds = questions.stream().map(InterviewQuestion::getId).collect(Collectors.toSet());
		Set<Long> applicableQuestionIds = questions.stream()
			.filter(question -> question.appliesTo(application.getPosition()))
			.map(InterviewQuestion::getId)
			.collect(Collectors.toSet());
		List<InterviewScoreInput> scoreInputs = input.scores() != null ? input.scores() : List.of();
		List<InterviewScore> scores = new ArrayList<>();
		Set<Long> seenQuestionIds = new HashSet<>();
		Set<Long> scoredQuestionIds = new HashSet<>();
		for (InterviewScoreInput scoreInput : scoreInputs) {
			// 운영진이 지운 등록 질문의 점수는 열려 있던 평가 화면이 다시 보내도 막지 않고 버림
			if (scoreInput.questionId() != null && !questionIds.contains(scoreInput.questionId())) {
				continue;
			}
			validateScore(scoreInput, applicableQuestionIds, seenQuestionIds);
			InterviewScore score = new InterviewScore(scoreInput.questionId(), scoreInput.questionText(),
				scoreInput.score(), scoreInput.memo());
			if (score.questionId() != null && score.score() != null) {
				scoredQuestionIds.add(score.questionId());
			}
			scores.add(useScore ? score : score.withoutScore());
		}

		if (useScore && submit && !scoredQuestionIds.containsAll(applicableQuestionIds)) {
			throw invalid(InterviewEvaluationInputReason.SCORE_REQUIRED)
				.addContext("applicationId", application.getId());
		}
		return scores;
	}

	private static void validateScore(InterviewScoreInput scoreInput, Set<Long> applicableQuestionIds,
		Set<Long> seenQuestionIds) {
		boolean registered = scoreInput.questionId() != null;
		boolean custom = scoreInput.questionText() != null && !scoreInput.questionText().isBlank();
		if (registered == custom) {
			throw invalid(InterviewEvaluationInputReason.QUESTION_REQUIRED)
				.addContext("questionId", scoreInput.questionId());
		}
		if (custom && scoreInput.questionText().length() > InterviewScore.CUSTOM_QUESTION_MAX_LENGTH) {
			throw invalid(InterviewEvaluationInputReason.QUESTION_TOO_LONG)
				.addContext("questionTextLength", scoreInput.questionText().length());
		}
		if (registered && !applicableQuestionIds.contains(scoreInput.questionId())) {
			throw invalid(InterviewEvaluationInputReason.QUESTION_NOT_IN_POSTING)
				.addContext("questionId", scoreInput.questionId());
		}
		if (registered && !seenQuestionIds.add(scoreInput.questionId())) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("duplicatedQuestionId", scoreInput.questionId());
		}
		Integer score = scoreInput.score();
		if (score != null && (score < InterviewScore.MIN_SCORE || score > InterviewScore.MAX_SCORE)) {
			throw invalid(InterviewEvaluationInputReason.INVALID_SCORE)
				.addContext("questionId", scoreInput.questionId())
				.addContext("score", score);
		}
		if (scoreInput.memo() != null && scoreInput.memo().length() > InterviewScore.MEMO_MAX_LENGTH) {
			throw invalid(InterviewEvaluationInputReason.MEMO_TOO_LONG)
				.addContext("questionId", scoreInput.questionId())
				.addContext("memoLength", scoreInput.memo().length());
		}
	}

	// 제출 전(DRAFT) 지원서는 평가 대상이 아니라 없는 것으로 본다
	private Application getSubmittedApplication(Long applicationId) {
		return applicationRepository.findById(applicationId)
			.filter(application -> !application.isDraft())
			.orElseThrow(() -> applicationNotFound(applicationId));
	}

	private void requireOperator(Long userId, Long organizationId) {
		if (!organizationAccessChecker.isOperatorOf(userId, organizationId)) {
			throw forbidden(userId, organizationId);
		}
	}

	private static BusinessException invalid(InterviewEvaluationInputReason reason) {
		return new BusinessException(CommonErrorCode.INVALID_INPUT, reason);
	}

	private static BusinessException forbidden(Long userId, Long organizationId) {
		return new BusinessException(CommonErrorCode.FORBIDDEN)
			.addContext("userId", userId)
			.addContext("organizationId", organizationId);
	}

	private static BusinessException applicationNotFound(Long applicationId) {
		return new BusinessException(EvaluationErrorCode.APPLICATION_NOT_FOUND)
			.addContext("applicationId", applicationId);
	}

}
