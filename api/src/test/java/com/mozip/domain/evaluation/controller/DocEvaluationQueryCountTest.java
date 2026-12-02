package com.mozip.domain.evaluation.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.function.Supplier;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.test.tester.GraphQlTester;
import org.springframework.graphql.test.tester.HttpGraphQlTester;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.entity.Answer;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.repository.AnswerRepository;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.Question;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

import jakarta.persistence.EntityManagerFactory;
import lombok.extern.slf4j.Slf4j;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
@Slf4j
class DocEvaluationQueryCountTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private BeanFactory beans;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private EntityManagerFactory entityManagerFactory;

	private DocEvaluationFixtures fixtures;
	private User operator;
	private Organization organization;
	private Posting posting;
	private String prefix;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beans);
		prefix = "배치 조회 " + System.nanoTime();
		organization = organizationWithSchool(0);
		operator = fixtures.user("운영진");
		fixtures.member(organization, operator, MemberRole.REPRESENTATIVE);
		posting = fixtures.posting(organization, true);
	}

	@ParameterizedTest
	@ValueSource(strings = {"docEvaluationApplications", "docEvaluationApplicationChips", "docEvaluationSummary"})
	@DisplayName("서류 평가 목록과 칩, 취합은 학교와 포지션이 다른 지원자가 늘어도 SQL 수가 일정하다")
	void evaluationQueriesHaveConstantQueryCount(String field) {
		String row = """
			application {
				id
				user { name school { name } experiences { title } }
				position { name posting { title } team { name organization { name school { name } } } }
				posting { organization { name school { name } } }
				answers { content question { title posting { title } position { name } } attachments { url } }
			}
			""";
		boolean chips = field.equals("docEvaluationApplicationChips");
		String selection = chips ? row : "rows { " + row + " }";
		String query = "query($postingId: ID!) { " + field + "(postingId: $postingId) { " + selection + " } }";
		String rowsPath = chips ? field : field + ".rows";
		HttpGraphQlTester asOperator = asUser(operator);
		addApplicant(0);
		long one = queries(() -> asOperator.document(query).variable("postingId", posting.getId()).execute(),
			rowsPath, 1);
		for (int i = 1; i < 8; i++) {
			addApplicant(i);
		}
		long eight = queries(() -> asOperator.document(query).variable("postingId", posting.getId()).execute(),
			rowsPath, 8);

		log.info("Query count {}: one={}, eight={}", field, one, eight);
		assertThat(eight).as("%s: 지원자 1명=%s, 8명=%s", field, one, eight).isEqualTo(one);
	}

	@Test
	@DisplayName("공고 카드의 단체 학교도 서로 다른 단체가 늘어도 한 번에 조회한다")
	void postingCardsBatchOrganizationSchools() {
		String query = """
			query($keyword: String!) {
				postings(filter: {keyword: $keyword}, size: 10) {
					items { id organization { name school { name } } }
				}
			}
			""";
		addRecruitingPosting(0);
		long one = queries(() -> graphQlTester.document(query).variable("keyword", prefix).execute(),
			"postings.items", 1);
		for (int i = 1; i < 8; i++) {
			addRecruitingPosting(i);
		}
		long eight = queries(() -> graphQlTester.document(query).variable("keyword", prefix).execute(),
			"postings.items", 8);

		log.info("Query count postingCards: one={}, eight={}", one, eight);
		assertThat(eight).isEqualTo(one);
	}

	@Test
	@DisplayName("학교와 팀이 없는 지원서도 중첩 필드는 null로 조회된다")
	void nullableAssociationsStayNull() {
		Application application = fixtures.submitted(posting, fixtures.position(posting, "팀 없는 포지션", 0), "지원자");
		asUser(operator).document("""
			query($postingId: ID!) {
				docEvaluationApplicationChips(postingId: $postingId) {
					application { id user { school { name } } position { team { name } } }
				}
			}
			""")
			.variable("postingId", posting.getId()).execute()
			.path("docEvaluationApplicationChips[0].application.id").entity(String.class)
			.isEqualTo(application.getId().toString())
			.path("docEvaluationApplicationChips[0].application.user.school").valueIsNull()
			.path("docEvaluationApplicationChips[0].application.position.team").valueIsNull();
	}

	// 데이터 준비 트랜잭션과 HTTP 요청을 분리해 1차 캐시가 N+1이나 지연 로딩 실패를 가리지 않게 함
	private void addApplicant(int index) {
		Team team = beans.getBean(TeamRepository.class).save(Team.create(organization, "팀 " + index, index));
		Position position = beans.getBean(PositionRepository.class)
			.save(Position.create(posting, team, "포지션 " + index, 1, index));
		Application application = fixtures.submitted(posting, position, "지원자 " + index);
		User applicant = beans.getBean(UserRepository.class).findById(application.getUser().getId()).orElseThrow();
		applicant.verifySchool(school(index + 1));
		beans.getBean(UserRepository.class).save(applicant);
		Question question = beans.getBean(QuestionRepository.class).save(Question.create(posting, position,
			QuestionType.TEXT, "질문 " + index, null, false, 500, null, null, null, null, null, null, null, index));
		beans.getBean(AnswerRepository.class).save(Answer.create(application, question, "답변 " + index));
	}

	private void addRecruitingPosting(int index) {
		Posting recruiting = Posting.create(organizationWithSchool(index + 20), prefix + " 공고 " + index);
		recruiting.publishNow(LocalDateTime.now());
		beans.getBean(PostingRepository.class).save(recruiting);
	}

	private Organization organizationWithSchool(int index) {
		return beans.getBean(OrganizationRepository.class).save(Organization.create(prefix + " 단체 " + index,
			OrganizationType.CLUB, null, OrganizationScope.CAMPUS, school(index), false, null, null));
	}

	private School school(int index) {
		return beans.getBean(SchoolRepository.class).save(School.create(prefix + " 학교 " + index, null));
	}

	private long queries(Supplier<GraphQlTester.Response> request, String rowsPath, int count) {
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		boolean enabled = statistics.isStatisticsEnabled();
		statistics.setStatisticsEnabled(true);
		statistics.clear();
		try {
			GraphQlTester.Response response = request.get();
			long queries = statistics.getPrepareStatementCount();
			response.errors().verify();
			response.path(rowsPath).entityList(Map.class).hasSize(count);
			String schoolPath = rowsPath + (rowsPath.equals("postings.items")
				? "[*].organization.school.name" : "[*].application.user.school.name");
			assertThat(response.path(schoolPath).entityList(String.class).get())
				.hasSize(count).doesNotHaveDuplicates().allMatch(name -> name.startsWith(prefix + " 학교 "));
			return queries;
		} finally {
			statistics.setStatisticsEnabled(enabled);
		}
	}

	private HttpGraphQlTester asUser(User user) {
		String token = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, token)).build();
	}
}
