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
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.entity.FinalResult;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.evaluation.dto.ConfirmFinalResultPayload;
import com.mozip.domain.evaluation.dto.SetFinalResultPayload;
import com.mozip.domain.evaluation.exception.EvaluationErrorCode;
import com.mozip.domain.evaluation.exception.FinalResultConfirmReason;
import com.mozip.domain.evaluation.exception.FinalResultConflictReason;
import com.mozip.domain.message.dto.ResultMessages;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.entity.MessageType;
import com.mozip.domain.message.exception.MessageConflictReason;
import com.mozip.domain.message.exception.MessageErrorCode;
import com.mozip.domain.message.service.MessageService;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.AssignRule;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.exception.PostingConflictReason;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.domain.user.entity.User;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.exception.ErrorCode;

import jakarta.persistence.EntityManager;

// 최종 결과 지정과 확정의 조건 검증, 확정 뒤 공고 단계 전환과 최종 결과 안내까지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class FinalResultServiceTest {

	@Autowired
	private FinalResultService finalResultService;

	@Autowired
	private PostingResultChecker postingResultChecker;

	@Autowired
	private PostingService postingService;

	@Autowired
	private MessageService messageService;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private ApplicationRepository applicationRepository;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private EntityManager entityManager;

	private DocEvaluationFixtures fixtures;
	private Organization organization;
	private User operator;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		organization = fixtures.organization();
		operator = fixtures.user("대표 운영진");
		fixtures.member(organization, operator, MemberRole.REPRESENTATIVE);
	}

	@Test
	@DisplayName("면접 공고는 면접 단계에서 서류 합격자 여러 명의 최종 결과를 한 번에 지정하고 현황이 같이 내려온다")
	void setsFinalResultForInterviewPosting() {
		Posting posting = interviewPosting();
		Application first = docResult(posting, "합격자 1", DocResult.PASS);
		Application second = docResult(posting, "합격자 2", DocResult.PASS);
		Application third = docResult(posting, "합격자 3", DocResult.PASS);
		docResult(posting, "서류 불합격자", DocResult.FAIL);
		flushAndClear();

		SetFinalResultPayload payload = finalResultService.setFinalResult(operator.getId(),
			List.of(second.getId(), first.getId(), first.getId()), FinalResult.PASS);

		assertThat(payload.applications()).extracting(Application::getId)
			.containsExactly(first.getId(), second.getId());
		assertThat(payload.finalResult()).isEqualTo(FinalResult.PASS);
		assertThat(payload.summary().totalCount()).isEqualTo(3);
		assertThat(payload.summary().passCount()).isEqualTo(2);
		assertThat(payload.summary().pendingCount()).isEqualTo(1);
		assertThat(payload.summary().canConfirm()).isFalse();

		SetFinalResultPayload changed = finalResultService.setFinalResult(operator.getId(),
			List.of(second.getId(), third.getId()), FinalResult.FAIL);
		assertThat(changed.summary().passCount()).isEqualTo(1);
		assertThat(changed.summary().failCount()).isEqualTo(2);
		assertThat(changed.summary().canConfirm()).isTrue();
		flushAndClear();
		assertThat(finalResultOf(first)).isEqualTo(FinalResult.PASS);
		assertThat(finalResultOf(second)).isEqualTo(FinalResult.FAIL);
	}

	@Test
	@DisplayName("면접 없는 공고는 서류 결과를 확정한 뒤 DOC_REVIEW와 DOC_RESULT_NOTICE 단계에서 최종 결과를 지정할 수 있다")
	void setsFinalResultForNonInterviewPosting() {
		Posting posting = fixtures.posting(organization, false);
		Application application = docResult(posting, "합격자", DocResult.PASS);
		flushAndClear();

		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
				List.of(application.getId()), FinalResult.PASS),
			EvaluationErrorCode.RESULT_NOT_SELECTABLE, FinalResultConflictReason.NOT_RESULT_STAGE);

		postingRepository.confirmDocResult(posting.getId(), LocalDateTime.now());
		assertThat(finalResultService.setFinalResult(operator.getId(), List.of(application.getId()),
			FinalResult.FAIL).summary().failCount()).isEqualTo(1);

		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_RESULT_NOTICE);
		assertThat(finalResultService.setFinalResult(operator.getId(), List.of(application.getId()),
			FinalResult.PASS).summary().canConfirm()).isTrue();
	}

	@Test
	@DisplayName("면접 공고가 면접 단계 전이면 최종 결과 지정은 EVALUATION_409, 확정은 EVALUATION_422(NOT_RESULT_STAGE)를 던진다")
	void rejectsBeforeInterviewStage() {
		Posting posting = interviewPostingUntil(PostingStatus.DOC_RESULT_NOTICE);
		Application application = docResult(posting, "합격자", DocResult.PASS);
		flushAndClear();

		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
				List.of(application.getId()), FinalResult.PASS),
			EvaluationErrorCode.RESULT_NOT_SELECTABLE, FinalResultConflictReason.NOT_RESULT_STAGE);
		assertBusinessException(() -> finalResultService.confirmFinalResult(operator.getId(), posting.getId()),
			EvaluationErrorCode.RESULT_NOT_CONFIRMABLE, FinalResultConfirmReason.NOT_RESULT_STAGE);
	}

	@Test
	@DisplayName("서류 합격자가 아닌 지원서가 섞이면 EVALUATION_409(NOT_DOC_PASSED)를 던지고 아무것도 바뀌지 않는다")
	void rejectsNonDocPassed() {
		Posting posting = interviewPosting();
		Application passed = docResult(posting, "합격자", DocResult.PASS);
		Application failed = docResult(posting, "서류 불합격자", DocResult.FAIL);
		flushAndClear();

		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
				List.of(passed.getId(), failed.getId()), FinalResult.PASS),
			EvaluationErrorCode.RESULT_NOT_SELECTABLE, FinalResultConflictReason.NOT_DOC_PASSED);
		flushAndClear();
		assertThat(finalResultOf(passed)).isEqualTo(FinalResult.PENDING);
	}

	@Test
	@DisplayName("빈 목록, 다른 공고 지원서 섞임, PENDING 지정은 COMMON_400이고 없거나 제출 전 지원서는 EVALUATION_404다")
	void rejectsInvalidInput() {
		Posting posting = interviewPosting();
		Application application = docResult(posting, "합격자", DocResult.PASS);
		Application other = docResult(interviewPosting(), "다른 공고 합격자", DocResult.PASS);
		Application draft = fixtures.draft(posting, null, "작성 중");
		flushAndClear();

		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(), List.of(),
			FinalResult.PASS), CommonErrorCode.INVALID_INPUT, null);
		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
			List.of(application.getId(), other.getId()), FinalResult.PASS), CommonErrorCode.INVALID_INPUT, null);
		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
			List.of(application.getId()), FinalResult.PENDING), CommonErrorCode.INVALID_INPUT, null);
		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
			List.of(application.getId(), Long.MAX_VALUE), FinalResult.PASS),
			EvaluationErrorCode.APPLICATION_NOT_FOUND, null);
		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
			List.of(draft.getId()), FinalResult.PASS), EvaluationErrorCode.APPLICATION_NOT_FOUND, null);
	}

	@Test
	@DisplayName("그 단체 운영진이 아니면 조회, 지정, 확정 모두 COMMON_403이고 없는 공고는 POSTING_404다")
	void rejectsNonOperator() {
		Posting posting = interviewPosting();
		Application application = docResult(posting, "합격자", DocResult.PASS);
		User outsider = fixtures.user("외부인");
		flushAndClear();

		assertBusinessException(() -> finalResultService.findSummary(outsider.getId(), posting.getId()),
			CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> finalResultService.setFinalResult(outsider.getId(),
			List.of(application.getId()), FinalResult.PASS), CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> finalResultService.confirmFinalResult(outsider.getId(), posting.getId()),
			CommonErrorCode.FORBIDDEN, null);
		assertBusinessException(() -> finalResultService.confirmFinalResult(operator.getId(), Long.MAX_VALUE),
			PostingErrorCode.NOT_FOUND, null);
	}

	@Test
	@DisplayName("최종 결과를 안 고른 서류 합격자가 남아 있으면 확정할 때 EVALUATION_422(RESULT_NOT_SELECTED)를 던진다")
	void rejectsConfirmWithPending() {
		Posting posting = interviewPosting();
		Application chosen = docResult(posting, "고른 합격자", DocResult.PASS);
		docResult(posting, "안 고른 합격자", DocResult.PASS);
		flushAndClear();
		finalResultService.setFinalResult(operator.getId(), List.of(chosen.getId()), FinalResult.PASS);

		assertBusinessException(() -> finalResultService.confirmFinalResult(operator.getId(), posting.getId()),
			EvaluationErrorCode.RESULT_NOT_CONFIRMABLE, FinalResultConfirmReason.RESULT_NOT_SELECTED);
		flushAndClear();
		assertThat(postingResultChecker.isFinalResultConfirmed(posting.getId())).isFalse();
	}

	@Test
	@DisplayName("확정하면 확정 시각이 남고 공고를 FINAL_RESULT로 넘길 수 있으며 그 뒤에는 지정과 재확정이 EVALUATION_423이다")
	void confirmsFinalResult() {
		Posting posting = interviewPosting();
		Application application = docResult(posting, "합격자", DocResult.PASS);
		flushAndClear();
		assertBusinessException(() -> postingService.advanceStatus(operator.getId(), posting.getId(),
			PostingStatus.FINAL_RESULT), PostingErrorCode.CONFLICT, PostingConflictReason.FINAL_RESULT_NOT_CONFIRMED);

		finalResultService.setFinalResult(operator.getId(), List.of(application.getId()), FinalResult.PASS);
		ConfirmFinalResultPayload payload = finalResultService.confirmFinalResult(operator.getId(), posting.getId());

		assertThat(payload.posting().getFinalResultConfirmedAt()).isNotNull();
		assertThat(payload.summary().finalResultConfirmedAt()).isNotNull();
		assertThat(payload.summary().canConfirm()).isFalse();
		assertThat(postingResultChecker.isFinalResultConfirmed(posting.getId())).isTrue();
		assertBusinessException(() -> finalResultService.setFinalResult(operator.getId(),
			List.of(application.getId()), FinalResult.FAIL), EvaluationErrorCode.RESULT_CONFIRMED, null);
		assertBusinessException(() -> finalResultService.confirmFinalResult(operator.getId(), posting.getId()),
			EvaluationErrorCode.RESULT_CONFIRMED, null);
		assertThat(postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.FINAL_RESULT)
			.getStatus()).isEqualTo(PostingStatus.FINAL_RESULT);
	}

	@Test
	@DisplayName("서류 합격자가 한 명도 없어도 최종 결과를 확정할 수 있다")
	void confirmsWithoutDocPassed() {
		Posting posting = interviewPosting();
		docResult(posting, "서류 불합격자", DocResult.FAIL);
		flushAndClear();

		assertThat(finalResultService.findSummary(operator.getId(), posting.getId()).canConfirm()).isTrue();
		ConfirmFinalResultPayload payload = finalResultService.confirmFinalResult(operator.getId(), posting.getId());
		assertThat(payload.summary().totalCount()).isZero();
		assertThat(payload.posting().isFinalResultConfirmed()).isTrue();
	}

	@Test
	@DisplayName("최종 결과 안내는 확정 전에는 MESSAGE_409이고, 확정 뒤에는 서류 합격자만 최종 결과에 따라 나눠 받는다")
	void buildsFinalResultMessages() {
		Posting posting = interviewPosting();
		Application passed = docResult(posting, "최종 합격자", DocResult.PASS);
		Application failed = docResult(posting, "최종 불합격자", DocResult.PASS);
		docResult(posting, "서류 불합격자", DocResult.FAIL);
		flushAndClear();
		finalResultService.setFinalResult(operator.getId(), List.of(passed.getId()), FinalResult.PASS);
		finalResultService.setFinalResult(operator.getId(), List.of(failed.getId()), FinalResult.FAIL);

		assertBusinessException(() -> messageService.getResultMessages(operator.getId(), posting.getId(),
			MessageType.FINAL_RESULT), MessageErrorCode.CONFLICT, MessageConflictReason.RESULT_NOT_CONFIRMED);

		finalResultService.confirmFinalResult(operator.getId(), posting.getId());
		ResultMessages messages = messageService.getResultMessages(operator.getId(), posting.getId(),
			MessageType.FINAL_RESULT);

		assertThat(messages.pass().target()).isEqualTo(MessageTarget.PASS);
		assertThat(messages.pass().recipients()).extracting(recipient -> recipient.application().getId())
			.containsExactly(passed.getId());
		assertThat(messages.fail().recipients()).extracting(recipient -> recipient.application().getId())
			.containsExactly(failed.getId());
		assertThat(messages.pass().template().subject()).contains("최종 결과");
	}

	// 면접 단계(INTERVIEW)까지 온 면접 공고
	private Posting interviewPosting() {
		return interviewPostingUntil(PostingStatus.INTERVIEW);
	}

	// 서류 결과를 확정하고 DOC_RESULT_NOTICE 또는 INTERVIEW까지 넘긴 면접 공고
	private Posting interviewPostingUntil(PostingStatus status) {
		Posting posting = Posting.create(organization, "최종 결과 테스트 공고 " + System.nanoTime());
		posting.updateInterviewStep(true, 20, 5, AssignRule.ALL_MEMBERS, null, null);
		posting.publishNow(LocalDateTime.now());
		posting.advanceStatus(PostingStatus.DOC_REVIEW, LocalDateTime.now());
		Long postingId = postingRepository.save(posting).getId();
		postingRepository.confirmDocResult(postingId, LocalDateTime.now());
		Posting confirmed = postingRepository.findById(postingId).orElseThrow();
		confirmed.advanceStatus(PostingStatus.DOC_RESULT_NOTICE, LocalDateTime.now());
		if (status == PostingStatus.INTERVIEW) {
			confirmed.advanceStatus(PostingStatus.INTERVIEW, LocalDateTime.now());
		}
		return postingRepository.saveAndFlush(confirmed);
	}

	// 공고 단계와 상관없이 서류 결과를 바로 넣은 제출 지원서
	private Application docResult(Posting posting, String applicantName, DocResult result) {
		Application application = fixtures.submitted(posting, null, applicantName);
		application.decideDocResult(result);
		return applicationRepository.save(application);
	}

	private FinalResult finalResultOf(Application application) {
		return applicationRepository.findById(application.getId()).orElseThrow().getFinalResult();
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
