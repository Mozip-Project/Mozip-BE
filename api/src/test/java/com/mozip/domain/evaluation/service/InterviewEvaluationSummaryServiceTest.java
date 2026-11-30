package com.mozip.domain.evaluation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;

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
import com.mozip.domain.evaluation.InterviewEvaluationFixtures;
import com.mozip.domain.evaluation.dto.DocSummarySort;
import com.mozip.domain.evaluation.dto.FinalResultTab;
import com.mozip.domain.evaluation.dto.InterviewEvaluationSummaryPage;
import com.mozip.domain.evaluation.dto.InterviewEvaluationSummaryRow;
import com.mozip.domain.evaluation.entity.InterviewScore;
import com.mozip.domain.evaluation.entity.Opinion;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewQuestion;
import com.mozip.domain.interview.exception.InterviewInputReason;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.User;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import jakarta.persistence.EntityManager;

// 면접 평가 취합. 지원자마다 그 면접 칸의 면접관 평가만 세는지, 탭과 필터, 정렬, 현황
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class InterviewEvaluationSummaryServiceTest {

	@Autowired
	private InterviewEvaluationSummaryService summaryService;

	@Autowired
	private ApplicationRepository applicationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private EntityManager entityManager;

	private DocEvaluationFixtures fixtures;
	private InterviewEvaluationFixtures interviewFixtures;
	private Organization organization;
	private User operator;
	private Member first;
	private Member second;
	private Member third;
	private Posting posting;
	private Position backend;
	private Position frontend;
	private InterviewQuestion question;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		interviewFixtures = new InterviewEvaluationFixtures(beanFactory, fixtures);
		organization = fixtures.organization();
		operator = fixtures.user("대표");
		first = fixtures.member(organization, operator, MemberRole.REPRESENTATIVE);
		second = fixtures.member(organization, fixtures.user("운영진 둘"), MemberRole.OPERATOR);
		third = fixtures.member(organization, fixtures.user("운영진 셋"), MemberRole.OPERATOR);
		posting = interviewFixtures.interviewPosting(organization, true);
		backend = fixtures.position(posting, "백엔드", 0);
		frontend = fixtures.position(posting, "프론트", 1);
		question = interviewFixtures.question(posting, null, "자기소개", 1);
	}

	@Test
	@DisplayName("지원자마다 그 면접 칸 면접관의 저장된 평가만 세고, 면접관 전원이 저장한 지원자끼리 순위를 매긴다")
	void countsOnlyInterviewersOfEachApplicant() {
		Application kim = interviewFixtures.docPassed(posting, backend, "김하나");
		Application lee = interviewFixtures.docPassed(posting, frontend, "이두리");
		Application park = interviewFixtures.docPassed(posting, backend, "박세나");
		Application unassigned = interviewFixtures.docPassed(posting, frontend, "최미배");
		Application docFailed = fixtures.submitted(posting, backend, "서류 불합격");
		docFailed.decideDocResult(DocResult.FAIL);
		Interview kimSlot = interviewFixtures.interview(posting, List.of(kim), List.of(first, second));
		interviewFixtures.interview(posting, List.of(lee, park), List.of(third));

		interviewFixtures.saved(kim, first, Opinion.PASS, scores(4));
		interviewFixtures.saved(kim, second, Opinion.HOLD, scores(5));
		// 면접관이 아닌 운영진의 평가는 세지 않음
		interviewFixtures.saved(kim, third, Opinion.FAIL, scores(1));
		interviewFixtures.saved(lee, third, Opinion.PASS, scores(5));
		interviewFixtures.drafted(park, third, Opinion.PASS);
		flushAndClear();

		InterviewEvaluationSummaryPage page = summaryService.findSummary(operator.getId(), posting.getId(), null,
			null, null, null, null);

		assertThat(page.totalCount()).isEqualTo(4);
		assertThat(page.rows()).extracting(row -> row.application().getId())
			.containsExactly(lee.getId(), kim.getId(), park.getId(), unassigned.getId());
		InterviewEvaluationSummaryRow kimRow = rowOf(page, kim);
		assertThat(kimRow.interview().getId()).isEqualTo(kimSlot.getId());
		assertThat(kimRow.averageScore()).isEqualTo(4.5);
		assertThat(kimRow.opinionCounts().pass()).isEqualTo(1);
		assertThat(kimRow.opinionCounts().hold()).isEqualTo(1);
		assertThat(kimRow.opinionCounts().fail()).isZero();
		assertThat(kimRow.opinionCounts().notEvaluated()).isZero();
		assertThat(kimRow.evaluationComplete()).isTrue();
		assertThat(kimRow.rank()).isEqualTo(2);
		assertThat(rowOf(page, lee).rank()).isEqualTo(1);

		InterviewEvaluationSummaryRow parkRow = rowOf(page, park);
		assertThat(parkRow.evaluationComplete()).isFalse();
		assertThat(parkRow.rank()).isNull();
		assertThat(parkRow.opinionCounts().notEvaluated()).isEqualTo(1);
		InterviewEvaluationSummaryRow unassignedRow = rowOf(page, unassigned);
		assertThat(unassignedRow.interview()).isNull();
		assertThat(unassignedRow.evaluationComplete()).isFalse();
		assertThat(unassignedRow.averageScore()).isNull();

		assertThat(page.summary().totalCount()).isEqualTo(4);
		assertThat(page.summary().pendingCount()).isEqualTo(4);
	}

	@Test
	@DisplayName("단체를 나간 면접관은 평가해야 하는 인원에서 빠지고 그 평가도 세지 않는다")
	void excludesLeftInterviewer() {
		Application kim = interviewFixtures.docPassed(posting, backend, "김하나");
		interviewFixtures.interview(posting, List.of(kim), List.of(first, second));
		interviewFixtures.saved(kim, first, Opinion.PASS, scores(3));
		interviewFixtures.saved(kim, second, Opinion.FAIL, scores(1));
		memberRepository.findById(second.getId()).orElseThrow().leave(LocalDateTime.now());
		flushAndClear();

		InterviewEvaluationSummaryRow row = summaryService.findSummary(operator.getId(), posting.getId(), null, null,
			null, null, null).rows().getFirst();

		assertThat(row.opinionCounts().fail()).isZero();
		assertThat(row.averageScore()).isEqualTo(3.0);
		assertThat(row.evaluationComplete()).isTrue();
	}

	@Test
	@DisplayName("탭은 최종 결과로 나누고, 포지션과 검색어를 적용한 탭별 건수와 이름 정렬이 맞게 나온다")
	void filtersByTabPositionAndKeyword() {
		Application kim = interviewFixtures.docPassed(posting, backend, "김하나");
		Application lee = interviewFixtures.docPassed(posting, frontend, "이두리");
		Application kang = interviewFixtures.docPassed(posting, backend, "강세나");
		kim.decideFinalResult(FinalResult.PASS);
		lee.decideFinalResult(FinalResult.FAIL);
		applicationRepository.saveAll(List.of(kim, lee));
		flushAndClear();

		InterviewEvaluationSummaryPage passed = summaryService.findSummary(operator.getId(), posting.getId(),
			FinalResultTab.PASS, null, null, null, null);
		assertThat(passed.rows()).extracting(row -> row.application().getId()).containsExactly(kim.getId());
		assertThat(passed.tabCounts().all()).isEqualTo(3);
		assertThat(passed.tabCounts().pass()).isEqualTo(1);
		assertThat(passed.tabCounts().fail()).isEqualTo(1);
		assertThat(passed.rows().getFirst().finalResult()).isEqualTo(FinalResult.PASS);

		InterviewEvaluationSummaryPage backendOnly = summaryService.findSummary(operator.getId(), posting.getId(),
			FinalResultTab.ALL, List.of(backend.getId()), null, DocSummarySort.NAME_ASC, 1);
		assertThat(backendOnly.rows()).extracting(row -> row.application().getId())
			.containsExactly(kang.getId(), kim.getId());
		assertThat(backendOnly.tabCounts().all()).isEqualTo(2);
		assertThat(backendOnly.positionCounts()).extracting(count -> count.count()).containsExactly(2, 1);

		InterviewEvaluationSummaryPage searched = summaryService.findSummary(operator.getId(), posting.getId(),
			null, null, "두리", null, null);
		assertThat(searched.rows()).extracting(row -> row.application().getId()).containsExactly(lee.getId());
		assertThat(searched.positionCounts()).extracting(count -> count.count()).containsExactly(0, 1);
	}

	@Test
	@DisplayName("운영진이 아니면 COMMON_403, 면접 없는 공고는 COMMON_400(NO_INTERVIEW), 다른 공고 포지션이나 page 0은 COMMON_400이다")
	void rejectsInvalidRequest() {
		User stranger = fixtures.user("남");
		Posting noInterview = fixtures.posting(organization, false);
		Position otherPosition = fixtures.position(noInterview, "다른 포지션", 0);

		assertThatThrownBy(() -> summaryService.findSummary(stranger.getId(), posting.getId(), null, null, null,
			null, null)).isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN);
		assertThatThrownBy(() -> summaryService.findSummary(operator.getId(), noInterview.getId(), null, null, null,
			null, null)).isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getReason()).isEqualTo(InterviewInputReason.NO_INTERVIEW.name());
		assertThatThrownBy(() -> summaryService.findSummary(operator.getId(), posting.getId(), null,
			List.of(otherPosition.getId()), null, null, null)).isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT);
		assertThatThrownBy(() -> summaryService.findSummary(operator.getId(), posting.getId(), null, null, null,
			null, 0)).isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	private List<InterviewScore> scores(int score) {
		return List.of(new InterviewScore(question.getId(), null, score, null));
	}

	private static InterviewEvaluationSummaryRow rowOf(InterviewEvaluationSummaryPage page, Application application) {
		return page.rows().stream()
			.filter(row -> row.application().getId().equals(application.getId()))
			.findFirst()
			.orElseThrow();
	}

	private void flushAndClear() {
		entityManager.flush();
		entityManager.clear();
	}

}
