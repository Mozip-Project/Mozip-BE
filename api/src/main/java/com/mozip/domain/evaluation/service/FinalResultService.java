package com.mozip.domain.evaluation.service;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.entity.FinalResult;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.dto.ConfirmFinalResultPayload;
import com.mozip.domain.evaluation.dto.FinalResultSummary;
import com.mozip.domain.evaluation.dto.SetFinalResultPayload;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.evaluation.exception.FinalResultConfirmReason;
import com.mozip.domain.evaluation.exception.FinalResultConflictReason;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.global.config.graphql.LocalDateTimeScalar;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 최종 결과 지정과 확정. 대상은 서류 합격자이고, 서류 결과처럼 공고 행을 잠그고 시작함
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FinalResultService {

	private final PostingRepository postingRepository;
	private final ApplicationRepository applicationRepository;
	private final OrganizationAccessChecker organizationAccessChecker;

	public FinalResultSummary findSummary(Long userId, Long postingId) {
		Posting posting = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> postingNotFound(postingId));
		requireOperator(userId, posting);
		return summarize(posting);
	}

	// 여러 지원자에게 같은 최종 결과를 한 번에 지정. 같은 값을 다시 보내도 그대로 성공
	@Transactional
	public SetFinalResultPayload setFinalResult(Long userId, List<Long> applicationIds, FinalResult result) {
		if (applicationIds == null || applicationIds.isEmpty()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("applicationIds", applicationIds);
		}
		Set<Long> ids = Set.copyOf(applicationIds);
		Map<Long, Application> found = applicationRepository.findAllById(ids).stream()
			.collect(Collectors.toMap(Application::getId, Function.identity()));
		if (found.size() != ids.size()) {
			throw new BusinessException(EvaluationErrorCode.APPLICATION_NOT_FOUND)
				.addContext("applicationIds", ids.stream().filter(id -> !found.containsKey(id)).sorted().toList());
		}
		// 지원서의 posting은 아직 프록시라 id만 꺼내고, 잠금 조회로 최신 값을 읽음
		Set<Long> postingIds = found.values().stream()
			.map(application -> application.getPosting().getId())
			.collect(Collectors.toSet());
		if (postingIds.size() > 1) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("postingIds", postingIds);
		}

		Long postingId = postingIds.iterator().next();
		Posting posting = postingRepository.findByIdWithOrganizationForUpdate(postingId)
			.orElseThrow(() -> postingNotFound(postingId));
		requireOperator(userId, posting);

		List<Application> applications = found.values().stream()
			.sorted(Comparator.comparing(Application::getId))
			.toList();
		List<Long> drafts = applications.stream().filter(Application::isDraft).map(Application::getId).toList();
		if (!drafts.isEmpty()) {
			throw new BusinessException(EvaluationErrorCode.APPLICATION_NOT_FOUND).addContext("applicationIds", drafts);
		}
		if (result == null || result == FinalResult.PENDING) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("result", result);
		}
		if (posting.isFinalResultConfirmed()) {
			throw resultConfirmed(postingId);
		}
		if (!isResultStage(posting)) {
			throw new BusinessException(EvaluationErrorCode.RESULT_NOT_SELECTABLE,
				FinalResultConflictReason.NOT_RESULT_STAGE)
				.addContext("postingId", postingId)
				.addContext("postingStatus", posting.getStatus())
				.addContext("docResultConfirmed", posting.isDocResultConfirmed());
		}
		List<Long> notPassed = applications.stream()
			.filter(application -> application.getDocResult() != DocResult.PASS)
			.map(Application::getId)
			.toList();
		if (!notPassed.isEmpty()) {
			throw new BusinessException(EvaluationErrorCode.RESULT_NOT_SELECTABLE,
				FinalResultConflictReason.NOT_DOC_PASSED)
				.addContext("applicationIds", notPassed);
		}

		applications.forEach(application -> application.decideFinalResult(result));
		return new SetFinalResultPayload(applications, result, summarize(posting));
	}

	// 최종 결과 확정. 조건 검사를 통과하면 조건부 UPDATE로 확정 시각을 채움
	@Transactional
	public ConfirmFinalResultPayload confirmFinalResult(Long userId, Long postingId) {
		Posting posting = postingRepository.findByIdWithOrganizationForUpdate(postingId)
			.orElseThrow(() -> postingNotFound(postingId));
		requireOperator(userId, posting);
		if (posting.isFinalResultConfirmed()) {
			throw resultConfirmed(postingId);
		}
		if (!isResultStage(posting)) {
			throw notConfirmable(FinalResultConfirmReason.NOT_RESULT_STAGE, postingId)
				.addContext("postingStatus", posting.getStatus())
				.addContext("docResultConfirmed", posting.isDocResultConfirmed());
		}
		// 서류 합격자가 없으면 고를 사람이 없어 바로 확정할 수 있음
		FinalResultSummary summary = summarize(posting);
		if (summary.pendingCount() > 0) {
			throw notConfirmable(FinalResultConfirmReason.RESULT_NOT_SELECTED, postingId)
				.addContext("totalCount", summary.totalCount())
				.addContext("pendingCount", summary.pendingCount());
		}

		// 잠금으로 이미 한 번에 하나만 들어오지만, 확정이 두 번 기록되지 않는다는 보장은 UPDATE 조건에 둠
		int updated = postingRepository.confirmFinalResult(postingId, LocalDateTime.now(LocalDateTimeScalar.ZONE));
		if (updated == 0) {
			throw resultConfirmed(postingId);
		}
		// UPDATE가 영속성 컨텍스트를 비우므로 확정 시각이 들어간 공고를 다시 읽음
		Posting confirmed = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> postingNotFound(postingId));
		return new ConfirmFinalResultPayload(confirmed, summarize(confirmed));
	}

	// 면접 평가 취합 화면도 같은 현황을 내려줌
	public FinalResultSummary summarize(Posting posting) {
		List<FinalResult> results = applicationRepository
			.findAllByPostingAndStatus(posting, ApplicationStatus.SUBMITTED)
			.stream()
			.filter(application -> application.getDocResult() == DocResult.PASS)
			.map(Application::getFinalResult)
			.toList();
		int pending = count(results, FinalResult.PENDING);
		boolean canConfirm = !posting.isFinalResultConfirmed() && isResultStage(posting) && pending == 0;
		return new FinalResultSummary(results.size(), count(results, FinalResult.PASS),
			count(results, FinalResult.FAIL), pending, canConfirm, posting.getFinalResultConfirmedAt());
	}

	// 면접 공고는 면접 단계에서, 면접 없는 공고는 서류 결과를 확정한 뒤 최종 결과 발표 전까지 고름
	private static boolean isResultStage(Posting posting) {
		PostingStatus status = posting.getStatus();
		if (posting.isHasInterview()) {
			return status == PostingStatus.INTERVIEW;
		}
		return posting.isDocResultConfirmed()
			&& (status == PostingStatus.DOC_REVIEW || status == PostingStatus.DOC_RESULT_NOTICE);
	}

	private static int count(List<FinalResult> results, FinalResult target) {
		return (int)results.stream().filter(result -> result == target).count();
	}

	private void requireOperator(Long userId, Posting posting) {
		Long organizationId = posting.getOrganization().getId();
		if (!organizationAccessChecker.isOperatorOf(userId, organizationId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("organizationId", organizationId);
		}
	}

	private static BusinessException notConfirmable(FinalResultConfirmReason reason, Long postingId) {
		return new BusinessException(EvaluationErrorCode.RESULT_NOT_CONFIRMABLE, reason)
			.addContext("postingId", postingId);
	}

	private static BusinessException postingNotFound(Long postingId) {
		return new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId);
	}

	private static BusinessException resultConfirmed(Long postingId) {
		return new BusinessException(EvaluationErrorCode.RESULT_CONFIRMED).addContext("postingId", postingId);
	}

}
