package com.mozip.domain.interview.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.interview.dto.InterviewQuestionInput;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.exception.InterviewInputReason;
import com.mozip.domain.interview.exception.InterviewQuestionInputReason;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// 면접 질문 등록. 운영진만 보고 고치며, 목록을 통째로 받아 교체함
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class InterviewQuestionService {

	private final InterviewQuestionRepository interviewQuestionRepository;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final OrganizationAccessChecker organizationAccessChecker;

	// 보낸 순서가 곧 질문 순서. id가 있으면 그 질문을 고치고, 목록에 없는 기존 질문은 지움
	// scorePerQuestion이 null이면 posting.interviewScorePerQuestion을 그대로 둠
	@Transactional
	public List<InterviewQuestion> save(Long userId, Long postingId, List<InterviewQuestionInput> inputs,
		Boolean scorePerQuestion) {
		// 같은 공고의 질문 저장이 겹쳐 서로의 교체를 덮어쓰지 않게 공고 행을 잠금
		Posting posting = postingRepository.findByIdWithOrganizationForUpdate(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		requireOperator(userId, posting);
		if (!posting.isHasInterview()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, InterviewInputReason.NO_INTERVIEW)
				.addContext("postingId", postingId);
		}
		// 임시저장 공고는 포지션을 지우고 다시 만들어서(PostingService.replacePositions) 포지션 질문이 공통 질문으로 바뀜
		if (posting.isDraft()) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT,
				InterviewQuestionInputReason.POSTING_NOT_PUBLISHED).addContext("postingId", postingId);
		}
		// 최종 결과 확정 뒤 질문이나 점수 사용 여부를 바꾸면 확정된 취합의 평균과 순위가 달라짐
		if (posting.isFinalResultConfirmed()) {
			throw new BusinessException(EvaluationErrorCode.RESULT_CONFIRMED).addContext("postingId", postingId);
		}

		List<InterviewQuestionInput> questionInputs = inputs == null ? List.of() : inputs;
		Map<Long, Position> positionById = positionRepository.findAllByPostingOrderBySortOrder(posting).stream()
			.collect(Collectors.toMap(Position::getId, Function.identity()));
		Map<Long, InterviewQuestion> existingById = interviewQuestionRepository
			.findAllByPostingOrderBySortOrderAscIdAsc(posting).stream()
			.collect(Collectors.toMap(InterviewQuestion::getId, Function.identity()));
		validate(questionInputs, positionById, existingById);

		Set<Long> keptIds = new HashSet<>();
		List<InterviewQuestion> saved = new ArrayList<>();
		for (int i = 0; i < questionInputs.size(); i++) {
			InterviewQuestionInput input = questionInputs.get(i);
			Position position = input.positionId() == null ? null : positionById.get(input.positionId());
			String content = input.content().strip();
			if (input.id() == null) {
				saved.add(InterviewQuestion.create(posting, position, content, i + 1));
				continue;
			}
			InterviewQuestion question = existingById.get(input.id());
			question.change(position, content, i + 1);
			keptIds.add(question.getId());
			saved.add(question);
		}
		interviewQuestionRepository.deleteAll(existingById.values().stream()
			.filter(question -> !keptIds.contains(question.getId()))
			.toList());
		interviewQuestionRepository.saveAll(saved);
		if (scorePerQuestion != null) {
			posting.changeInterviewScorePerQuestion(scorePerQuestion);
		}
		return saved;
	}

	private static void validate(List<InterviewQuestionInput> inputs, Map<Long, Position> positionById,
		Map<Long, InterviewQuestion> existingById) {
		Set<Long> seenIds = new HashSet<>();
		for (InterviewQuestionInput input : inputs) {
			if (input.content() == null || input.content().isBlank()) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT,
					InterviewQuestionInputReason.CONTENT_REQUIRED).addContext("questionId", input.id());
			}
			if (input.content().strip().length() > InterviewQuestion.CONTENT_MAX_LENGTH) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT,
					InterviewQuestionInputReason.CONTENT_TOO_LONG)
					.addContext("questionId", input.id())
					.addContext("contentLength", input.content().strip().length());
			}
			if (input.positionId() != null && !positionById.containsKey(input.positionId())) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT,
					InterviewQuestionInputReason.POSITION_NOT_IN_POSTING).addContext("positionId", input.positionId());
			}
			if (input.id() != null && (!existingById.containsKey(input.id()) || !seenIds.add(input.id()))) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT,
					InterviewQuestionInputReason.QUESTION_NOT_IN_POSTING).addContext("questionId", input.id());
			}
		}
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
