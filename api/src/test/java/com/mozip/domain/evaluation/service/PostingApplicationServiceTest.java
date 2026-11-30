package com.mozip.domain.evaluation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.util.ArrayList;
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
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.evaluation.dto.ApplicationSort;
import com.mozip.domain.evaluation.dto.PositionCount;
import com.mozip.domain.evaluation.dto.PostingApplicationPage;
import com.mozip.domain.evaluation.dto.PostingApplicationRow;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.user.entity.User;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;
import com.mozip.global.exception.ErrorCode;

// 지원자 관리 목록 검증. 포지션 둘(개발, 디자인)에 제출 지원서 넷, 임시 저장 하나를 둔다
// 만든 순서가 제출 순서라 최신순이면 역순으로 나온다
// 김하나: 개발 / 이두리: 개발 / 박세찬: 디자인 / 김세나: 디자인 / 최임시: 개발, 제출 전
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class PostingApplicationServiceTest {

	@Autowired
	private PostingApplicationService postingApplicationService;

	@Autowired
	private BeanFactory beanFactory;

	private DocEvaluationFixtures fixtures;
	private Organization organization;
	private User operator;
	private Posting posting;
	private Position development;
	private Position design;
	private Application hana;
	private Application duri;
	private Application sechan;
	private Application sena;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		organization = fixtures.organization();
		operator = fixtures.user("운영진");
		fixtures.member(organization, operator, MemberRole.OPERATOR);
		posting = fixtures.posting(organization, false);
		development = fixtures.position(posting, "개발", 0);
		design = fixtures.position(posting, "디자인", 1);
		hana = fixtures.submitted(posting, development, "김하나");
		duri = fixtures.submitted(posting, development, "이두리");
		sechan = fixtures.submitted(posting, design, "박세찬");
		sena = fixtures.submitted(posting, design, "김세나");
		fixtures.draft(posting, development, "최임시");
	}

	@Test
	@DisplayName("조건 없이 부르면 제출된 지원서만 최신순으로 나오고 포지션별 건수가 포지션 순서대로 붙는다")
	void defaults() {
		PostingApplicationPage page = find(null, null, null, null);

		assertThat(applicationsOf(page)).containsExactly(sena, sechan, duri, hana);
		assertThat(page.totalCount()).isEqualTo(4);
		assertThat(page.positionCounts()).extracting(PositionCount::position, PositionCount::count)
			.containsExactly(tuple(development, 2),
				tuple(design, 2));
		assertThat(page.page()).isEqualTo(1);
		assertThat(page.totalPages()).isEqualTo(1);
	}

	@Test
	@DisplayName("포지션 탭은 목록과 쪽 수만 줄이고 전체 숫자와 포지션별 건수는 그대로 둔다")
	void positionTab() {
		PostingApplicationPage page = find(design.getId(), null, null, null);

		assertThat(applicationsOf(page)).containsExactly(sena, sechan);
		assertThat(page.totalCount()).isEqualTo(4);
		assertThat(page.positionCounts()).extracting(PositionCount::count).containsExactly(2, 2);
	}

	@Test
	@DisplayName("검색어는 이름 부분 일치로 거르고 탭 숫자도 검색 결과 기준으로 바뀐다. 지원자가 없는 포지션도 0으로 남는다")
	void keyword() {
		PostingApplicationPage page = find(null, " 하나 ", null, null);

		assertThat(applicationsOf(page)).containsExactly(hana);
		assertThat(page.totalCount()).isEqualTo(1);
		assertThat(page.positionCounts()).extracting(PositionCount::count).containsExactly(1, 0);
	}

	@Test
	@DisplayName("검색 결과가 없으면 빈 목록에 쪽 수 0이다")
	void noMatch() {
		PostingApplicationPage page = find(design.getId(), "없는이름", null, null);

		assertThat(page.rows()).isEmpty();
		assertThat(page.totalCount()).isZero();
		assertThat(page.totalPages()).isZero();
	}

	@Test
	@DisplayName("정렬 기준을 바꾸면 그 순서로 나온다")
	void sort() {
		assertThat(applicationsOf(find(null, null, ApplicationSort.SUBMITTED_ASC, null)))
			.containsExactly(hana, duri, sechan, sena);
		assertThat(applicationsOf(find(null, null, ApplicationSort.NAME_ASC, null)))
			.containsExactly(sena, hana, sechan, duri);
		assertThat(applicationsOf(find(null, null, ApplicationSort.NAME_DESC, null)))
			.containsExactly(duri, sechan, hana, sena);
	}

	@Test
	@DisplayName("한 쪽에 10건씩 나누고 범위를 넘는 쪽은 빈 목록이다")
	void paging() {
		List<Application> more = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			more.add(fixtures.submitted(posting, development, "추가" + i));
		}

		PostingApplicationPage first = find(null, null, ApplicationSort.SUBMITTED_ASC, 1);
		PostingApplicationPage second = find(null, null, ApplicationSort.SUBMITTED_ASC, 2);
		PostingApplicationPage third = find(null, null, ApplicationSort.SUBMITTED_ASC, 3);

		assertThat(first.rows()).hasSize(10);
		assertThat(applicationsOf(second)).containsExactly(more.get(6), more.get(7));
		assertThat(second.totalPages()).isEqualTo(2);
		assertThat(third.rows()).isEmpty();
		assertThat(third.page()).isEqualTo(3);
	}

	@Test
	@DisplayName("결과 발표 전이어도 운영진이 지정한 서류와 최종 결과가 그대로 나온다")
	void showsRealResults() {
		hana.decideDocResult(DocResult.PASS);
		hana.decideFinalResult(FinalResult.PASS);
		duri.decideDocResult(DocResult.FAIL);

		List<PostingApplicationRow> rows = find(null, null, ApplicationSort.SUBMITTED_ASC, null).rows();

		assertThat(rows.get(0).docResult()).isEqualTo(DocResult.PASS);
		assertThat(rows.get(0).finalResult()).isEqualTo(FinalResult.PASS);
		assertThat(rows.get(1).docResult()).isEqualTo(DocResult.FAIL);
		assertThat(rows.get(2).docResult()).isEqualTo(DocResult.PENDING);
		assertThat(rows.get(2).finalResult()).isEqualTo(FinalResult.PENDING);
	}

	@Test
	@DisplayName("포지션 없는 모집이면 포지션별 건수가 빈 배열이다")
	void noPositions() {
		Posting plain = fixtures.posting(organization, false);
		Application only = fixtures.submitted(plain, null, "홍길동");

		PostingApplicationPage page = postingApplicationService.findApplications(operator.getId(), plain.getId(),
			null, null, null, null);

		assertThat(applicationsOf(page)).containsExactly(only);
		assertThat(page.positionCounts()).isEmpty();
	}

	@Test
	@DisplayName("공고가 없으면 POSTING_404, 운영진이 아니면 COMMON_403이다")
	void notFoundAndForbidden() {
		assertBusinessException(() -> postingApplicationService.findApplications(operator.getId(), -1L, null, null,
			null, null), PostingErrorCode.NOT_FOUND);
		User outsider = fixtures.user("외부인");
		assertBusinessException(() -> postingApplicationService.findApplications(outsider.getId(), posting.getId(),
			null, null, null, null), CommonErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("page가 1 미만이거나 positionId가 다른 공고 포지션이면 COMMON_400이다")
	void invalidInput() {
		assertBusinessException(() -> find(null, null, null, 0), CommonErrorCode.INVALID_INPUT);
		Position otherPosition = fixtures.position(fixtures.posting(organization, false), "다른 공고", 0);
		assertBusinessException(() -> find(otherPosition.getId(), null, null, null), CommonErrorCode.INVALID_INPUT);
	}

	private PostingApplicationPage find(Long positionId, String keyword, ApplicationSort sort, Integer page) {
		return postingApplicationService.findApplications(operator.getId(), posting.getId(), positionId, keyword, sort,
			page);
	}

	private List<Application> applicationsOf(PostingApplicationPage page) {
		return page.rows().stream().map(PostingApplicationRow::application).toList();
	}

	private void assertBusinessException(ThrowingCallable call, ErrorCode errorCode) {
		assertThatThrownBy(call)
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> assertThat(((BusinessException)e).getErrorCode()).isEqualTo(errorCode));
	}

}
