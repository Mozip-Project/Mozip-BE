package com.mozip.domain.evaluation.service;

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
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.evaluation.InterviewEvaluationFixtures;
import com.mozip.domain.evaluation.dto.InterviewEvaluationInput;
import com.mozip.domain.evaluation.dto.InterviewScoreInput;
import com.mozip.domain.evaluation.entity.InterviewEvaluation;
import com.mozip.domain.evaluation.entity.InterviewEvaluationStatus;
import com.mozip.domain.evaluation.entity.InterviewScore;
import com.mozip.domain.evaluation.entity.Opinion;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.evaluation.exception.InterviewEvaluationInputReason;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.exception.InterviewInputReason;
import com.mozip.domain.interview.repository.InterviewQuestionRepository;
import com.mozip.domain.interview.repository.InterviewerRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.exception.ErrorCode;

import jakarta.persistence.EntityManager;

// 면접 평가 저장(자동 저장, 저장 버튼)과 조회, 면접관 권한과 입력 검사
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class InterviewEvaluationServiceTest {

	@Autowired
	private InterviewEvaluationService interviewEvaluationService;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private InterviewQuestionRepository interviewQuestionRepository;

	@Autowired
	private InterviewerRepository interviewerRepository;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private EntityManager entityManager;

	private DocEvaluationFixtures fixtures;
	private InterviewEvaluationFixtures interviewFixtures;
	private Organization organization;
	private User interviewerUser;
	private Member interviewer;
	private User otherOperator;
	private Posting posting;
	private Position backend;
	private Position frontend;
	private InterviewQuestion commonQuestion;
	private InterviewQuestion backendQuestion;
	private InterviewQuestion frontendQuestion;
	private Application application;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		interviewFixtures = new InterviewEvaluationFixtures(beanFactory, fixtures);
		organization = fixtures.organization();
		interviewerUser = fixtures.user("면접관");
		interviewer = fixtures.member(organization, interviewerUser, MemberRole.REPRESENTATIVE);
		otherOperator = fixtures.user("다른 운영진");
		fixtures.member(organization, otherOperator, MemberRole.OPERATOR);

		posting = interviewFixtures.interviewPosting(organization, true);
		backend = fixtures.position(posting, "백엔드", 0);
		frontend = fixtures.position(posting, "프론트", 1);
		commonQuestion = interviewFixtures.question(posting, null, "자기소개", 1);
		backendQuestion = interviewFixtures.question(posting, backend, "백엔드 경험", 2);
		frontendQuestion = interviewFixtures.question(posting, frontend, "프론트 경험", 3);
		application = interviewFixtures.docPassed(posting, backend, "지원자");
		interviewFixtures.interview(posting, List.of(application), List.of(interviewer));
	}

	@Test
	@DisplayName("면접관이 자동 저장하면 DRAFT, 저장 버튼을 누르면 SAVED가 되고 그 뒤 자동 저장은 저장 버튼처럼 검사한다")
	void autoSaveThenSubmit() {
		assertThat(interviewEvaluationService.findMyEvaluation(interviewerUser.getId(), application.getId())).isNull();

		InterviewEvaluation drafted = interviewEvaluationService.save(interviewerUser.getId(), application.getId(),
			new InterviewEvaluationInput(null, "작성 중", List.of(registered(commonQuestion, 3, null)), false));
		assertThat(drafted.getStatus()).isEqualTo(InterviewEvaluationStatus.DRAFT);
		assertThat(drafted.getSubmittedAt()).isNull();
		assertThat(interviewEvaluationService.findEvaluations(otherOperator.getId(), application.getId())).isEmpty();

		InterviewEvaluation saved = interviewEvaluationService.save(interviewerUser.getId(), application.getId(),
			new InterviewEvaluationInput(Opinion.PASS, "좋음", List.of(
				registered(commonQuestion, 4, "또렷함"),
				registered(backendQuestion, 5, null),
				new InterviewScoreInput(null, "즉석 질문", 2, "답이 짧음")), true));
		assertThat(saved.getId()).isEqualTo(drafted.getId());
		assertThat(saved.getStatus()).isEqualTo(InterviewEvaluationStatus.SAVED);
		assertThat(saved.getSubmittedAt()).isNotNull();
		flushAndClear();

		InterviewEvaluation mine = interviewEvaluationService.findMyEvaluation(interviewerUser.getId(),
			application.getId());
		// DB는 마이크로초까지만 저장하므로 다시 읽은 값으로 비교
		LocalDateTime submittedAt = mine.getSubmittedAt();
		assertThat(mine.getOpinion()).isEqualTo(Opinion.PASS);
		assertThat(mine.getMemo()).isEqualTo("좋음");
		assertThat(mine.getScores()).containsExactly(
			new InterviewScore(commonQuestion.getId(), null, 4, "또렷함"),
			new InterviewScore(backendQuestion.getId(), null, 5, null),
			new InterviewScore(null, "즉석 질문", 2, "답이 짧음"));
		// 단체의 다른 운영진도 저장된 평가를 볼 수 있음
		assertThat(interviewEvaluationService.findEvaluations(otherOperator.getId(), application.getId()))
			.extracting(InterviewEvaluation::getId).containsExactly(saved.getId());

		InterviewEvaluation autoSavedAgain = interviewEvaluationService.save(interviewerUser.getId(),
			application.getId(), new InterviewEvaluationInput(Opinion.HOLD, null, List.of(
				registered(commonQuestion, 3, null), registered(backendQuestion, 3, null)), false));
		assertThat(autoSavedAgain.getStatus()).isEqualTo(InterviewEvaluationStatus.SAVED);
		assertThat(autoSavedAgain.getSubmittedAt()).isEqualTo(submittedAt);
		assertThat(autoSavedAgain.getOpinion()).isEqualTo(Opinion.HOLD);

		// SAVED 평가에서 의견이나 필수 점수를 비우는 자동 저장은 막아서 취합에 빈 의견이 섞이지 않게 함
		assertInvalid(new InterviewEvaluationInput(null, null, List.of(
				registered(commonQuestion, 3, null), registered(backendQuestion, 3, null)), false),
			InterviewEvaluationInputReason.OPINION_REQUIRED);
		assertInvalid(new InterviewEvaluationInput(Opinion.PASS, null, null, false),
			InterviewEvaluationInputReason.SCORE_REQUIRED);
	}

	@Test
	@DisplayName("운영진이 지운 등록 질문의 점수를 평가 화면이 다시 보내면 막지 않고 버린다")
	void dropsScoresOfDeletedQuestion() {
		Long deletedQuestionId = backendQuestion.getId();
		interviewQuestionRepository.delete(backendQuestion);
		flushAndClear();

		InterviewEvaluation saved = interviewEvaluationService.save(interviewerUser.getId(), application.getId(),
			new InterviewEvaluationInput(Opinion.PASS, null, List.of(
				registered(commonQuestion, 4, null),
				new InterviewScoreInput(deletedQuestionId, null, 5, "지워진 질문")), true));

		assertThat(saved.getScores()).containsExactly(new InterviewScore(commonQuestion.getId(), null, 4, null));
	}

	@Test
	@DisplayName("면접 칸에서 빠진 면접관의 평가는 평가 목록에 나오지 않는다")
	void hidesEvaluationOfRemovedInterviewer() {
		interviewEvaluationService.save(interviewerUser.getId(), application.getId(),
			new InterviewEvaluationInput(Opinion.PASS, null, List.of(
				registered(commonQuestion, 4, null), registered(backendQuestion, 4, null)), true));
		interviewerRepository.deleteAll(interviewerRepository.findAll().stream()
			.filter(found -> found.getMember().getId().equals(interviewer.getId()))
			.toList());
		flushAndClear();

		assertThat(interviewEvaluationService.findEvaluations(otherOperator.getId(), application.getId())).isEmpty();
	}

	@Test
	@DisplayName("질문별 점수를 안 쓰는 공고면 점수는 지우고 질문별 메모만 남기며 점수 없이 저장할 수 있다")
	void dropsScoresWhenScoringIsOff() {
		Posting noScore = interviewFixtures.interviewPosting(organization, false);
		InterviewQuestion question = interviewFixtures.question(noScore, null, "자기소개", 1);
		Application target = interviewFixtures.docPassed(noScore, null, "점수 없는 지원자");
		interviewFixtures.interview(noScore, List.of(target), List.of(interviewer));

		InterviewEvaluation saved = interviewEvaluationService.save(interviewerUser.getId(), target.getId(),
			new InterviewEvaluationInput(Opinion.FAIL, null, List.of(registered(question, 5, "메모")), true));

		assertThat(saved.getScores()).containsExactly(new InterviewScore(question.getId(), null, null, "메모"));
	}

	@Test
	@DisplayName("그 지원자의 면접관이 아니거나 면접 칸에 배정되지 않은 지원자면 COMMON_403이다")
	void onlyInterviewerCanSave() {
		Application unassigned = interviewFixtures.docPassed(posting, backend, "미배정 지원자");
		User stranger = fixtures.user("남");
		InterviewEvaluationInput input = new InterviewEvaluationInput(null, null, null, false);

		assertBusinessException(() -> interviewEvaluationService.save(otherOperator.getId(), application.getId(),
			input), CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> interviewEvaluationService.save(interviewerUser.getId(), unassigned.getId(),
			input), CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> interviewEvaluationService.save(stranger.getId(), application.getId(), input),
			CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> interviewEvaluationService.findEvaluations(stranger.getId(),
			application.getId()), CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> interviewEvaluationService.save(interviewerUser.getId(), Long.MAX_VALUE,
			input), EvaluationErrorCode.APPLICATION_NOT_FOUND, null);
	}

	@Test
	@DisplayName("저장 버튼은 의견과 해당 포지션 질문 전부의 점수가 있어야 하고, 입력이 틀리면 COMMON_400과 reason을 던진다")
	void rejectsInvalidInput() {
		assertInvalid(new InterviewEvaluationInput(null, null, null, true),
			InterviewEvaluationInputReason.OPINION_REQUIRED);
		assertInvalid(new InterviewEvaluationInput(Opinion.PASS, null, List.of(registered(commonQuestion, 4, null)),
			true), InterviewEvaluationInputReason.SCORE_REQUIRED);
		assertInvalid(new InterviewEvaluationInput(null, null, List.of(registered(frontendQuestion, 4, null)), false),
			InterviewEvaluationInputReason.QUESTION_NOT_IN_POSTING);
		assertInvalid(new InterviewEvaluationInput(null, null,
				List.of(new InterviewScoreInput(commonQuestion.getId(), "둘 다 보냄", 3, null)), false),
			InterviewEvaluationInputReason.QUESTION_REQUIRED);
		assertInvalid(new InterviewEvaluationInput(null, null,
				List.of(new InterviewScoreInput(null, "가".repeat(301), null, null)), false),
			InterviewEvaluationInputReason.QUESTION_TOO_LONG);
		assertInvalid(new InterviewEvaluationInput(null, null, List.of(registered(commonQuestion, 6, null)), false),
			InterviewEvaluationInputReason.INVALID_SCORE);
		assertInvalid(new InterviewEvaluationInput(null, "가".repeat(301), null, false),
			InterviewEvaluationInputReason.MEMO_TOO_LONG);
		assertInvalid(new InterviewEvaluationInput(null, null,
				List.of(registered(commonQuestion, 3, null), registered(commonQuestion, 4, null)), false), null);
	}

	@Test
	@DisplayName("최종 결과를 확정한 뒤면 EVALUATION_423, 면접 없는 공고면 COMMON_400(NO_INTERVIEW)이다")
	void rejectsAfterConfirmAndWithoutInterview() {
		Posting noInterview = fixtures.posting(organization, false);
		Application noInterviewApplication = fixtures.submitted(noInterview, null, "면접 없는 지원자");
		InterviewEvaluationInput input = new InterviewEvaluationInput(null, null, null, false);

		assertBusinessException(() -> interviewEvaluationService.save(interviewerUser.getId(),
				noInterviewApplication.getId(), input),
			CommonErrorCode.INVALID_INPUT, InterviewInputReason.NO_INTERVIEW);

		postingRepository.confirmFinalResult(posting.getId(), LocalDateTime.now());
		flushAndClear();
		assertBusinessException(() -> interviewEvaluationService.save(interviewerUser.getId(), application.getId(),
			input), EvaluationErrorCode.RESULT_CONFIRMED, null);
	}

	private void assertInvalid(InterviewEvaluationInput input, Enum<?> reason) {
		assertBusinessException(() -> interviewEvaluationService.save(interviewerUser.getId(), application.getId(),
			input), CommonErrorCode.INVALID_INPUT, reason);
	}

	private static InterviewScoreInput registered(InterviewQuestion question, Integer score, String memo) {
		return new InterviewScoreInput(question.getId(), null, score, memo);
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
