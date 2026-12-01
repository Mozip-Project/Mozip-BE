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

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.evaluation.DocEvaluationFixtures;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 못 보는 것: 스키마와 Java 매핑, 트랜잭션 밖에서 하위 필드가 풀리는지, 에러 코드가 응답에 담기는지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class ReviewerGraphqlControllerTest {

	private static final String ASSIGN_MUTATION = """
		mutation($postingId: ID!, $input: [ReviewerInput!]!) {
			assignReviewers(postingId: $postingId, input: $input) {
				id
				posting { id title }
				position { name team { id } }
				member { role user { name } }
			}
		}
		""";

	private static final String REVIEWERS_QUERY = """
		query($postingId: ID!) {
			reviewers(postingId: $postingId) { id position { name } member { user { name } } }
		}
		""";

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private BeanFactory beanFactory;

	private DocEvaluationFixtures fixtures;
	private User operator;
	private Member staff;
	private Posting posting;
	private Position backend;

	@BeforeEach
	void setUp() {
		fixtures = new DocEvaluationFixtures(beanFactory);
		Organization organization = fixtures.organization();
		operator = fixtures.user("대표 운영진");
		fixtures.member(organization, operator, MemberRole.REPRESENTATIVE);
		staff = fixtures.member(organization, fixtures.user("부원 운영진"), MemberRole.OPERATOR);
		posting = fixtures.posting(organization, false);
		backend = fixtures.position(posting, "백엔드", 0);
	}

	@Test
	@DisplayName("평가자를 지정하면 하위 필드가 풀리고, 전체 포지션 지정은 position이 null이며 조회에도 나온다")
	void assignsAndQueries() {
		Map<String, Object> allPositions = new HashMap<>();
		allPositions.put("positionId", null);
		allPositions.put("memberIds", List.of(staff.getId()));
		GraphQlTester.Response assigned = asUser(operator).document(ASSIGN_MUTATION)
			.variable("postingId", posting.getId())
			.variable("input", List.of(
				Map.of("positionId", backend.getId(), "memberIds", List.of(staff.getId())),
				allPositions))
			.execute();
		assigned.path("assignReviewers[*].member.user.name").entityList(String.class)
			.containsExactly("부원 운영진", "부원 운영진");
		assigned.path("assignReviewers[0].posting.id").entity(String.class).isEqualTo(posting.getId().toString());
		assigned.path("assignReviewers[0].position.name").entity(String.class).isEqualTo("백엔드");
		assigned.path("assignReviewers[0].member.role").entity(String.class).isEqualTo("OPERATOR");
		assigned.path("assignReviewers[1].position").valueIsNull();

		asUser(operator).document(REVIEWERS_QUERY)
			.variable("postingId", posting.getId())
			.execute()
			.path("reviewers[*].position.name").entityList(String.class).containsExactly("백엔드");
	}

	@Test
	@DisplayName("운영진이 아니면 COMMON_403, 같은 포지션이 두 번이면 COMMON_400과 reason이 응답에 담긴다")
	void returnsErrorCodes() {
		asUser(fixtures.user("다른 회원")).document(ASSIGN_MUTATION)
			.variable("postingId", posting.getId())
			.variable("input", List.of())
			.execute()
			.errors()
			.expect(e -> "COMMON_403".equals(e.getExtensions().get("code")));

		Map<String, Object> duplicated = Map.of("positionId", backend.getId(), "memberIds", List.of(staff.getId()));
		asUser(operator).document(ASSIGN_MUTATION)
			.variable("postingId", posting.getId())
			.variable("input", List.of(duplicated, duplicated))
			.execute()
			.errors()
			.expect(e -> "COMMON_400".equals(e.getExtensions().get("code"))
				&& "POSITION_DUPLICATED".equals(e.getExtensions().get("reason")));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
