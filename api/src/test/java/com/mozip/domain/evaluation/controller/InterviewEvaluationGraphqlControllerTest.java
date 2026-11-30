package com.mozip.domain.evaluation.controller;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
import org.springframework.transaction.support.TransactionTemplate;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.evaluation.InterviewEvaluationFixtures;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 못 보는 것: 스키마와 Java 매핑, 트랜잭션 밖에서 하위 필드가 풀리는지, 면접 질문이 운영진에게만 보이는지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class InterviewEvaluationGraphqlControllerTest {

	private static final String SAVE_QUESTIONS_MUTATION = """
		mutation($postingId: ID!, $questions: [InterviewQuestionInput!]!, $scorePerQuestion: Boolean) {
			saveInterviewQuestions(postingId: $postingId, questions: $questions, scorePerQuestion: $scorePerQuestion) {
				id content sortOrder
				position { name }
				posting { id interviewScorePerQuestion }
			}
		}
		""";

	private static final String POSTING_QUESTIONS_QUERY = """
		query($id: ID!) {
			posting(id: $id) {
				interviewQuestions { id content position { name } }
			}
		}
		""";

	private static final String SAVE_EVALUATION_MUTATION = """
		mutation($applicationId: ID!, $input: InterviewEvaluationInput!) {
			saveInterviewEvaluation(applicationId: $applicationId, input: $input) {
				id status opinion memo submittedAt updatedAt
				application { id user { name } }
				member { role user { name } }
				scores { question { id content } customQuestion score memo }
			}
		}
		""";

	private static final String EVALUATIONS_QUERY = """
		query($applicationId: ID!) {
			myInterviewEvaluation(applicationId: $applicationId) { id status }
			interviewEvaluations(applicationId: $applicationId) { id member { user { name } } }
		}
		""";

	private static final String SUMMARY_QUERY = """
		query($postingId: ID!, $tab: FinalResultTab) {
			interviewEvaluationSummary(postingId: $postingId, tab: $tab) {
				rows {
					application { id user { name } }
					finalResult
					interview { id }
					rank averageScore evaluationComplete
					opinionCounts { pass hold fail notEvaluated }
				}
				totalCount
				tabCounts { all pass fail }
				positionCounts { position { name } count }
				page totalPages
				summary { totalCount pendingCount canConfirm }
			}
		}
		""";

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private BeanFactory beanFactory;

	@Autowired
	private TransactionTemplate transactionTemplate;

	private DocEvaluationFixtures fixtures;
	private InterviewEvaluationFixtures interviewFixtures;
	private User interviewerUser;
	private User otherOperator;
	private Member interviewer;
	private Posting posting;
	private Position backend;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		interviewFixtures = new InterviewEvaluationFixtures(beanFactory, fixtures);
		Organization organization = fixtures.organization();
		interviewerUser = fixtures.user("면접관");
		interviewer = fixtures.member(organization, interviewerUser, MemberRole.REPRESENTATIVE);
		otherOperator = fixtures.user("다른 운영진");
		fixtures.member(organization, otherOperator, MemberRole.OPERATOR);
		// 서류 결과 확정은 UPDATE 쿼리라 트랜잭션 안에서 부름
		posting = transactionTemplate.execute(status -> interviewFixtures.interviewPosting(organization, false));
		backend = fixtures.position(posting, "백엔드", 0);
	}

	@Test
	@DisplayName("면접 질문을 저장하면 하위 필드가 풀리고, posting.interviewQuestions는 운영진에게만 채워진다")
	void savesQuestionsAndHidesFromOthers() {
		GraphQlTester.Response saved = asUser(interviewerUser).document(SAVE_QUESTIONS_MUTATION)
			.variable("postingId", posting.getId())
			.variable("questions", List.of(
				Map.of("content", "자기소개"),
				Map.of("positionId", backend.getId(), "content", "백엔드 경험")))
			.variable("scorePerQuestion", true)
			.execute();
		saved.path("saveInterviewQuestions[*].content").entityList(String.class)
			.containsExactly("자기소개", "백엔드 경험");
		saved.path("saveInterviewQuestions[*].sortOrder").entityList(Integer.class).containsExactly(1, 2);
		saved.path("saveInterviewQuestions[0].position").valueIsNull();
		saved.path("saveInterviewQuestions[1].position.name").entity(String.class).isEqualTo("백엔드");
		saved.path("saveInterviewQuestions[0].posting.interviewScorePerQuestion").entity(Boolean.class)
			.isEqualTo(true);

		asUser(otherOperator).document(POSTING_QUESTIONS_QUERY)
			.variable("id", posting.getId())
			.execute()
			.path("posting.interviewQuestions[*].content").entityList(String.class)
			.containsExactly("자기소개", "백엔드 경험");
		graphQlTester.document(POSTING_QUESTIONS_QUERY)
			.variable("id", posting.getId())
			.execute()
			.path("posting.interviewQuestions").entityList(Object.class).hasSize(0);
		asUser(fixtures.user("남")).document(POSTING_QUESTIONS_QUERY)
			.variable("id", posting.getId())
			.execute()
			.path("posting.interviewQuestions").entityList(Object.class).hasSize(0);
	}

	@Test
	@DisplayName("면접관이 평가를 저장하면 하위 필드가 풀리고 조회와 취합 목록에 반영된다")
	void savesEvaluationAndShowsInSummary() {
		Application application = interviewFixtures.docPassed(posting, backend, "김하나");
		Interview slot = interviewFixtures.interview(posting, List.of(application), List.of(interviewer));

		Map<String, Object> custom = new HashMap<>();
		custom.put("questionText", "즉석 질문");
		custom.put("memo", "답이 좋음");
		GraphQlTester.Response saved = asUser(interviewerUser).document(SAVE_EVALUATION_MUTATION)
			.variable("applicationId", application.getId())
			.variable("input", Map.of("opinion", "PASS", "memo", "종합", "scores", List.of(custom), "submit", true))
			.execute();
		saved.path("saveInterviewEvaluation.status").entity(String.class).isEqualTo("SAVED");
		saved.path("saveInterviewEvaluation.opinion").entity(String.class).isEqualTo("PASS");
		saved.path("saveInterviewEvaluation.application.user.name").entity(String.class).isEqualTo("김하나");
		saved.path("saveInterviewEvaluation.member.user.name").entity(String.class).isEqualTo("면접관");
		saved.path("saveInterviewEvaluation.scores[0].question").valueIsNull();
		saved.path("saveInterviewEvaluation.scores[0].customQuestion").entity(String.class).isEqualTo("즉석 질문");
		saved.path("saveInterviewEvaluation.scores[0].memo").entity(String.class).isEqualTo("답이 좋음");
		String evaluationId = saved.path("saveInterviewEvaluation.id").entity(String.class).get();

		GraphQlTester.Response evaluations = asUser(otherOperator).document(EVALUATIONS_QUERY)
			.variable("applicationId", application.getId())
			.execute();
		evaluations.path("myInterviewEvaluation").valueIsNull();
		evaluations.path("interviewEvaluations[*].id").entityList(String.class).containsExactly(evaluationId);
		evaluations.path("interviewEvaluations[0].member.user.name").entity(String.class).isEqualTo("면접관");

		GraphQlTester.Response summary = asUser(otherOperator).document(SUMMARY_QUERY)
			.variable("postingId", posting.getId())
			.execute();
		summary.path("interviewEvaluationSummary.totalCount").entity(Integer.class).isEqualTo(1);
		summary.path("interviewEvaluationSummary.rows[0].application.user.name").entity(String.class)
			.isEqualTo("김하나");
		summary.path("interviewEvaluationSummary.rows[0].finalResult").entity(String.class).isEqualTo("PENDING");
		summary.path("interviewEvaluationSummary.rows[0].interview.id").entity(String.class)
			.isEqualTo(slot.getId().toString());
		summary.path("interviewEvaluationSummary.rows[0].rank").entity(Integer.class).isEqualTo(1);
		summary.path("interviewEvaluationSummary.rows[0].averageScore").valueIsNull();
		summary.path("interviewEvaluationSummary.rows[0].evaluationComplete").entity(Boolean.class).isEqualTo(true);
		summary.path("interviewEvaluationSummary.rows[0].opinionCounts.pass").entity(Integer.class).isEqualTo(1);
		summary.path("interviewEvaluationSummary.tabCounts.all").entity(Integer.class).isEqualTo(1);
		summary.path("interviewEvaluationSummary.positionCounts[0].position.name").entity(String.class)
			.isEqualTo("백엔드");
		summary.path("interviewEvaluationSummary.summary.pendingCount").entity(Integer.class).isEqualTo(1);
		summary.path("interviewEvaluationSummary.summary.canConfirm").entity(Boolean.class).isEqualTo(false);

		asUser(otherOperator).document(SUMMARY_QUERY)
			.variable("postingId", posting.getId())
			.variable("tab", "PASS")
			.execute()
			.path("interviewEvaluationSummary.rows").entityList(Object.class).hasSize(0);
	}

	@Test
	@DisplayName("면접관이 아닌 운영진이 평가를 저장하면 COMMON_403이 응답에 담긴다")
	void rejectsNonInterviewer() {
		Application application = interviewFixtures.docPassed(posting, backend, "김하나");
		interviewFixtures.interview(posting, List.of(application), List.of(interviewer));

		asUser(otherOperator).document(SAVE_EVALUATION_MUTATION)
			.variable("applicationId", application.getId())
			.variable("input", Map.of("memo", "작성 중"))
			.execute()
			.errors()
			.expect(e -> "COMMON_403".equals(e.getExtensions().get("code")));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
