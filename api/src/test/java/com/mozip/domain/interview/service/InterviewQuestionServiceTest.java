package com.mozip.domain.interview.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.interview.dto.InterviewQuestionInput;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.exception.InterviewInputReason;
import com.mozip.domain.interview.exception.InterviewQuestionInputReason;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.AssignRule;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.exception.ErrorCode;

import jakarta.persistence.EntityManager;

// 면접 질문 전체 저장(추가, 수정, 순서, 삭제)과 입력 검사
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class InterviewQuestionServiceTest {

	@Autowired
	private InterviewQuestionService interviewQuestionService;

	@Autowired
	private InterviewQuestionRepository interviewQuestionRepository;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private EntityManager entityManager;

	private DocEvaluationFixtures fixtures;
	private Organization organization;
	private User operator;
	private Posting posting;
	private Position backend;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		organization = fixtures.organization();
		operator = fixtures.user("대표 운영진");
		fixtures.member(organization, operator, MemberRole.REPRESENTATIVE);
		posting = interviewPosting(organization);
		backend = fixtures.position(posting, "백엔드", 0);
	}

	@Test
	@DisplayName("보낸 순서대로 질문을 만들고, 다시 저장하면 id가 있는 질문은 고치고 빠진 질문은 지운다")
	void savesWholeList() {
		List<InterviewQuestion> created = interviewQuestionService.save(operator.getId(), posting.getId(), List.of(
			new InterviewQuestionInput(null, null, "  자기소개 해 주세요  "),
			new InterviewQuestionInput(null, backend.getId(), "써 본 프레임워크는?"),
			new InterviewQuestionInput(null, null, "지울 질문")), true);

		assertThat(created).extracting(InterviewQuestion::getContent)
			.containsExactly("자기소개 해 주세요", "써 본 프레임워크는?", "지울 질문");
		assertThat(created).extracting(InterviewQuestion::getSortOrder).containsExactly(1, 2, 3);
		flushAndClear();
		assertThat(postingRepository.findById(posting.getId()).orElseThrow().getInterviewScorePerQuestion())
			.isTrue();

		Long first = created.get(0).getId();
		Long second = created.get(1).getId();
		interviewQuestionService.save(operator.getId(), posting.getId(), List.of(
			new InterviewQuestionInput(second, null, "써 본 프레임워크와 이유는?"),
			new InterviewQuestionInput(null, backend.getId(), "새 질문"),
			new InterviewQuestionInput(first, null, "자기소개 해 주세요")), null);
		flushAndClear();

		List<InterviewQuestion> reloaded = interviewQuestionRepository
			.findAllByPostingOrderBySortOrderAscIdAsc(postingRepository.findById(posting.getId()).orElseThrow());
		assertThat(reloaded).extracting(InterviewQuestion::getContent)
			.containsExactly("써 본 프레임워크와 이유는?", "새 질문", "자기소개 해 주세요");
		assertThat(reloaded.get(0).getId()).isEqualTo(second);
		assertThat(reloaded.get(0).getPosition()).isNull();
		assertThat(reloaded.get(2).getId()).isEqualTo(first);
		// scorePerQuestion을 안 보내면 그대로 둠
		assertThat(postingRepository.findById(posting.getId()).orElseThrow().getInterviewScorePerQuestion())
			.isTrue();

		interviewQuestionService.save(operator.getId(), posting.getId(), List.of(), false);
		flushAndClear();
		Posting cleared = postingRepository.findById(posting.getId()).orElseThrow();
		assertThat(interviewQuestionRepository.findAllByPostingOrderBySortOrderAscIdAsc(cleared)).isEmpty();
		assertThat(cleared.getInterviewScorePerQuestion()).isFalse();
	}

	@Test
	@DisplayName("내용이 비었거나 300자를 넘거나, 다른 공고의 포지션이나 질문이거나, 같은 id를 두 번 보내면 COMMON_400이다")
	void rejectsInvalidInput() {
		Posting other = interviewPosting(organization);
		Position otherPosition = fixtures.position(other, "다른 포지션", 0);
		Long otherQuestionId = interviewQuestionService.save(operator.getId(), other.getId(),
			List.of(new InterviewQuestionInput(null, null, "다른 공고 질문")), null).getFirst().getId();
		Long questionId = interviewQuestionService.save(operator.getId(), posting.getId(),
			List.of(new InterviewQuestionInput(null, null, "질문")), null).getFirst().getId();

		assertBusinessException(() -> save(new InterviewQuestionInput(null, null, "   ")),
			CommonErrorCode.INVALID_INPUT, InterviewQuestionInputReason.CONTENT_REQUIRED);
		assertBusinessException(() -> save(new InterviewQuestionInput(null, null, "가".repeat(301))),
			CommonErrorCode.INVALID_INPUT, InterviewQuestionInputReason.CONTENT_TOO_LONG);
		assertBusinessException(() -> save(new InterviewQuestionInput(null, otherPosition.getId(), "질문")),
			CommonErrorCode.INVALID_INPUT, InterviewQuestionInputReason.POSITION_NOT_IN_POSTING);
		assertBusinessException(() -> save(new InterviewQuestionInput(otherQuestionId, null, "질문")),
			CommonErrorCode.INVALID_INPUT, InterviewQuestionInputReason.QUESTION_NOT_IN_POSTING);
		assertBusinessException(() -> save(new InterviewQuestionInput(questionId, null, "질문"),
				new InterviewQuestionInput(questionId, null, "질문 둘")),
			CommonErrorCode.INVALID_INPUT, InterviewQuestionInputReason.QUESTION_NOT_IN_POSTING);
	}

	@Test
	@DisplayName("운영진이 아니면 COMMON_403, 없는 공고는 POSTING_404, 면접 없는 공고와 게시 전 공고는 COMMON_400, 최종 결과 확정 뒤는 EVALUATION_423이다")
	void rejectsAccessAndPosting() {
		User stranger = fixtures.user("남");
		Posting noInterview = fixtures.posting(organization, false);
		List<InterviewQuestionInput> inputs = List.of(new InterviewQuestionInput(null, null, "질문"));

		assertBusinessException(() -> interviewQuestionService.save(stranger.getId(), posting.getId(), inputs, null),
			CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> interviewQuestionService.save(operator.getId(), Long.MAX_VALUE, inputs, null),
			PostingErrorCode.NOT_FOUND, null);
		assertBusinessException(
			() -> interviewQuestionService.save(operator.getId(), noInterview.getId(), inputs, null),
			CommonErrorCode.INVALID_INPUT, InterviewInputReason.NO_INTERVIEW);

		Posting draft = Posting.create(organization, "게시 전 면접 공고 " + System.nanoTime());
		draft.updateInterviewStep(true, 20, 5, AssignRule.ALL_MEMBERS, null, null);
		postingRepository.save(draft);
		assertBusinessException(() -> interviewQuestionService.save(operator.getId(), draft.getId(), inputs, null),
			CommonErrorCode.INVALID_INPUT, InterviewQuestionInputReason.POSTING_NOT_PUBLISHED);

		postingRepository.confirmFinalResult(posting.getId(), LocalDateTime.now());
		entityManager.flush();
		entityManager.clear();
		assertBusinessException(() -> interviewQuestionService.save(operator.getId(), posting.getId(), inputs, null),
			EvaluationErrorCode.RESULT_CONFIRMED, null);
	}

	private List<InterviewQuestion> save(InterviewQuestionInput... inputs) {
		return interviewQuestionService.save(operator.getId(), posting.getId(), List.of(inputs), null);
	}

	// 서류 평가 단계(DOC_REVIEW)까지 온 면접 공고
	private Posting interviewPosting(Organization organization) {
		Posting posting = Posting.create(organization, "면접 질문 테스트 공고 " + System.nanoTime());
		posting.updateInterviewStep(true, 20, 5, AssignRule.ALL_MEMBERS, null, null);
		posting.publishNow(LocalDateTime.now());
		posting.advanceStatus(PostingStatus.DOC_REVIEW, LocalDateTime.now());
		return postingRepository.save(posting);
	}

	private void assertBusinessException(ThrowingCallable call, ErrorCode errorCode, Enum<?> reason) {
		assertThatThrownBy(call)
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				assertThat(((BusinessException)e).getErrorCode()).isEqualTo(errorCode);
				assertThat(((BusinessException)e).getReason()).isEqualTo(reason == null ? null : reason.name());
			});
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}

}
