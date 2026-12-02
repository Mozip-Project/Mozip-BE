package com.mozip.domain.evaluation.controller;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.graphql.test.tester.HttpGraphQlTester;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 못 보는 것: 스키마와 DTO 필드가 맞물리는지, 인자 기본값이 들어가는지,
// 지원서의 가려진 결과와 행의 실제 결과가 따로 내려가는지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class PostingApplicationGraphqlControllerTest {

	private static final String POSTING_APPLICATIONS = """
		query($postingId: ID!, $positionId: ID, $keyword: String) {
			postingApplications(postingId: $postingId, positionId: $positionId, keyword: $keyword) {
				rows {
					application { id user { name } position { name } submittedAt docResult }
					docResult
					finalResult
				}
				totalCount
				positionCounts { position { id name } count }
				page
				totalPages
			}
		}
		""";

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private ApplicationRepository applicationRepository;

	private DocEvaluationFixtures fixtures;
	private User operator;
	private Posting posting;
	private Position development;
	private Position design;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		Organization organization = fixtures.organization();
		operator = fixtures.user("운영진");
		fixtures.member(organization, operator, MemberRole.OPERATOR);
		posting = fixtures.posting(organization, false);
		development = fixtures.position(posting, "개발", 0);
		design = fixtures.position(posting, "디자인", 1);
		Application hana = fixtures.submitted(posting, development, "김하나");
		hana.decideDocResult(DocResult.PASS);
		applicationRepository.save(hana);
		fixtures.submitted(posting, design, "이두리");
	}

	@Test
	@DisplayName("기본값으로 부르면 최신순 첫 쪽이 나오고 행의 docResult는 실제 값, application.docResult는 PENDING이다")
	void defaults() {
		GraphQlTester.Response response = asUser(operator).document(POSTING_APPLICATIONS)
			.variable("postingId", posting.getId())
			.execute();

		response.path("postingApplications.rows[*].application.user.name").entityList(String.class)
			.containsExactly("이두리", "김하나");
		response.path("postingApplications.rows[*].application.position.name").entityList(String.class)
			.containsExactly("디자인", "개발");
		response.path("postingApplications.rows[1].docResult").entity(String.class).isEqualTo("PASS");
		response.path("postingApplications.rows[1].application.docResult").entity(String.class).isEqualTo("PENDING");
		response.path("postingApplications.rows[1].finalResult").entity(String.class).isEqualTo("PENDING");
		response.path("postingApplications.rows[0].application.submittedAt").hasValue();
		response.path("postingApplications.totalCount").entity(Integer.class).isEqualTo(2);
		response.path("postingApplications.positionCounts[*].position.name").entityList(String.class)
			.containsExactly("개발", "디자인");
		response.path("postingApplications.positionCounts[*].count").entityList(Integer.class)
			.containsExactly(1, 1);
		response.path("postingApplications.page").entity(Integer.class).isEqualTo(1);
		response.path("postingApplications.totalPages").entity(Integer.class).isEqualTo(1);
	}

	@Test
	@DisplayName("포지션 탭과 검색어를 넘기면 목록이 줄고 전체 숫자는 검색어로만 센다")
	void filters() {
		asUser(operator).document(POSTING_APPLICATIONS)
			.variable("postingId", posting.getId())
			.variable("positionId", design.getId())
			.variable("keyword", "두리")
			.execute()
			.path("postingApplications.rows[*].application.user.name").entityList(String.class)
			.containsExactly("이두리")
			.path("postingApplications.totalCount").entity(Integer.class).isEqualTo(1)
			.path("postingApplications.positionCounts[*].count").entityList(Integer.class).containsExactly(0, 1);
	}

	@Test
	@DisplayName("그 단체 운영진이 아니면 COMMON_403, 다른 공고 포지션을 넘기면 COMMON_400이다")
	void errors() {
		asUser(fixtures.user("외부인")).document(POSTING_APPLICATIONS)
			.variable("postingId", posting.getId())
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));

		Position otherPosition = fixtures.position(fixtures.posting(fixtures.organization(), false), "다른 공고", 0);
		asUser(operator).document(POSTING_APPLICATIONS)
			.variable("postingId", posting.getId())
			.variable("positionId", otherPosition.getId())
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400"));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
