package com.mozip.devtools.authbypass;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.user.entity.Authority;
import com.mozip.devtools.seed.SeedFixtures;
import com.mozip.devtools.seed.SeedRunner;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.evaluation.dto.DocEvaluationApplicationPage;
import com.mozip.domain.evaluation.service.DocEvaluationService;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.repository.InterviewTimeRangeRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.security.AdminOnlyTestController;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

import jakarta.servlet.http.Cookie;

@Import({TestcontainersConfiguration.class, AdminOnlyTestController.class})
@SpringBootTest(properties = {"auth.bypass.enabled=true", "auth.cors.allowed-origins=https://allowed.test"})
@AutoConfigureMockMvc
class AuthBypassIntegrationTest {

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private QuestionRepository questionRepository;

	@Autowired
	private InterviewTimeRangeRepository interviewTimeRangeRepository;

	@Autowired
	private ApplicationService applicationService;

	@Autowired
	private DocEvaluationService docEvaluationService;

	@Autowired
	private SeedRunner seedRunner;

	@Test
	@DisplayName("인증 우회가 켜져 있으면 토큰 없이 @PreAuthorize가 달린 API도 호출할 수 있다")
	void bypassUrlAndMethodSecurity() throws Exception {
		mockMvc.perform(get(AdminOnlyTestController.PATH))
			.andExpect(status().isOk());
	}

	@Test
	@DisplayName("앱 시작 시 역할별 개발용 회원이 만들어진다")
	void devUsersCreated() {
		for (MockRole role : MockRole.values()) {
			User user = userRepository.findByPhone(role.getPhone()).orElseThrow();
			assertThat(user.getAuthority()).isEqualTo(role.getAuthority());
			assertThat(user.getLastRole()).isEqualTo(role.getLastRole());
		}
	}

	@Test
	@Transactional
	@DisplayName("앱 시작 시 개발용 운영진은 개발용 단체의 대표자로 등록된다")
	void devOperatorIsRepresentativeOfSeedOrganization() {
		List<Member> memberships = memberRepository.findAllByUserIdAndLeftAtIsNull(userId(MockRole.OPERATOR));

		assertThat(memberships).hasSize(1);
		assertThat(memberships.getFirst().getRole()).isEqualTo(MemberRole.REPRESENTATIVE);
		assertThat(memberships.getFirst().getOrganization().getName()).isEqualTo(SeedFixtures.ORGANIZATION_NAME);
	}

	@Test
	@Transactional
	@DisplayName("앱 시작 시 개발용 단체에 모집 중 공고 1개, 문항 3개, 제출된 지원서 10개가 만들어진다")
	void seedPostingWithSubmittedApplications() {
		List<Posting> postings = seedPostings();

		assertThat(postings).hasSize(1);
		Posting posting = postings.getFirst();
		assertThat(posting.getStatus()).isEqualTo(PostingStatus.RECRUITING);
		assertThat(questionRepository.findAllByPostingOrderBySortOrder(posting)).hasSize(3);
		List<Application> applications = applicationService.getSubmittedApplications(posting.getId());
		assertThat(applications).hasSize(10);
		assertThat(applications).extracting(application -> application.getUser().getName())
			.containsExactlyInAnyOrderElementsOf(SeedFixtures.APPLICANT_NAMES);

		// 개발용 운영진으로 서류 평가 목록을 바로 볼 수 있어야 함
		DocEvaluationApplicationPage page = docEvaluationService.findApplications(userId(MockRole.OPERATOR),
			posting.getId(), null, null, null, null, null);
		assertThat(page.totalCount()).isEqualTo(10);
		assertThat(page.tabCounts().notEvaluated()).isEqualTo(10);
	}

	@Test
	@Transactional
	@DisplayName("앱 시작 시 개발용 단체에 서류 평가 단계의 면접 공고 1개와 제출된 지원서 10개가 만들어진다")
	void seedInterviewPostingInDocReview() {
		List<Posting> postings = seedPostings(SeedFixtures.INTERVIEW_POSTING_TITLE);

		assertThat(postings).hasSize(1);
		Posting posting = postings.getFirst();
		assertThat(posting.getStatus()).isEqualTo(PostingStatus.DOC_REVIEW);
		assertThat(posting.isHasInterview()).isTrue();
		assertThat(interviewTimeRangeRepository.findAllByPostingOrderByDateAscStartTimeAsc(posting)).hasSize(2);
		assertThat(applicationService.getSubmittedApplications(posting.getId())).hasSize(10);
	}

	@Test
	@Transactional
	@DisplayName("시드를 다시 실행해도 공고와 지원서가 더 쌓이지 않는다")
	void seedIsIdempotent() {
		seedRunner.run(new DefaultApplicationArguments());

		List<Posting> postings = seedPostings();
		assertThat(postings).hasSize(1);
		assertThat(applicationService.getSubmittedApplications(postings.getFirst().getId())).hasSize(10);
		assertThat(seedPostings(SeedFixtures.INTERVIEW_POSTING_TITLE)).hasSize(1);
		assertThat(memberRepository.findAllByUserIdAndLeftAtIsNull(userId(MockRole.OPERATOR))).hasSize(1);
	}

	@Test
	@DisplayName("개발용 회원은 비밀번호가 무작위라 로그인 API로는 로그인할 수 없다")
	void devUserCannotLogin() throws Exception {
		mockMvc.perform(post("/auth/login")
				.contentType(MediaType.APPLICATION_JSON)
				.content("""
					{"phone": "%s", "password": "mozip1234"}
					""".formatted(MockRole.ADMIN.getPhone())))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("AUTH_001"));
	}

	@Test
	@DisplayName("X-Mock-Role 헤더가 없으면 기본 역할(APPLICANT) 개발용 회원으로 인증된다")
	void defaultRole() throws Exception {
		Long applicantId = userId(MockRole.APPLICANT);

		mockMvc.perform(get(AdminOnlyTestController.ME_PATH))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.userId").value(applicantId))
			.andExpect(jsonPath("$.data.authority").value("USER"));
	}

	@Test
	@DisplayName("X-Mock-Role 헤더로 역할을 고르면 해당 개발용 회원으로 인증된다 (대소문자 무관)")
	void selectRole() throws Exception {
		mockMvc.perform(get(AdminOnlyTestController.ME_PATH).header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "admin"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.userId").value(userId(MockRole.ADMIN)))
			.andExpect(jsonPath("$.data.authority").value("ADMIN"));

		mockMvc.perform(get(AdminOnlyTestController.ME_PATH)
				.header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "OPERATOR"))
			.andExpect(jsonPath("$.data.userId").value(userId(MockRole.OPERATOR)));
	}

	@Test
	@DisplayName("X-Mock-Role 헤더 값이 잘못되면 400으로 응답한다")
	void invalidRole() throws Exception {
		mockMvc.perform(get(AdminOnlyTestController.ME_PATH).header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "KING"))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.code").value("COMMON_400"));
	}

	@Test
	@DisplayName("인증 우회 중에는 X-Mock-Role 헤더가 CORS 허용 목록에 추가된다")
	void mockRoleHeaderAllowedInCors() throws Exception {
		mockMvc.perform(options("/auth/login")
				.header(HttpHeaders.ORIGIN, "https://allowed.test")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
				.header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, MockAuthenticationFilter.MOCK_ROLE_HEADER))
			.andExpect(status().isOk())
			.andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS,
				Matchers.containsString(MockAuthenticationFilter.MOCK_ROLE_HEADER)));
	}

	@Test
	@DisplayName("토큰이 있으면 X-Mock-Role 헤더보다 토큰 인증이 우선이다")
	void tokenWins() throws Exception {
		Cookie cookie = new Cookie(AuthCookieManager.ACCESS_TOKEN_COOKIE,
			jwtProvider.createAccessToken(999L, Authority.USER));

		mockMvc.perform(get(AdminOnlyTestController.ME_PATH).cookie(cookie)
				.header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "ADMIN"))
			.andExpect(jsonPath("$.data.userId").value(999))
			.andExpect(jsonPath("$.data.authority").value("USER"));
	}

	@Test
	@DisplayName("NONE을 지정하면 토큰 없는 REST와 GraphQL 요청은 로그인 필요로 거절한다")
	void noMockRequiresAuthentication() throws Exception {
		mockMvc.perform(get(AdminOnlyTestController.ME_PATH)
				.header(MockAuthenticationFilter.MOCK_ROLE_HEADER, " none "))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("COMMON_401"));
		mockMvc.perform(post("/graphql").contentType(MediaType.APPLICATION_JSON)
				.header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "NONE")
				.content("{\"query\":\"{ me { id } }\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.errors[0].extensions.code").value("COMMON_401"));
	}

	@Test
	@DisplayName("잘못된 JWT는 ADMIN 목 역할을 지정해도 REST와 GraphQL에서 AUTH_003으로 거절한다")
	void invalidTokenCannotFallBackToMockUser() throws Exception {
		Cookie cookie = new Cookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, "invalid-token");
		mockMvc.perform(get(AdminOnlyTestController.ME_PATH).cookie(cookie)
				.header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "ADMIN"))
			.andExpect(status().isUnauthorized())
			.andExpect(jsonPath("$.code").value("AUTH_003"));
		mockMvc.perform(post("/graphql").cookie(cookie).contentType(MediaType.APPLICATION_JSON)
				.content("{\"query\":\"{ me { id } }\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.errors[0].extensions.code").value("AUTH_003"));
	}

	@Test
	@DisplayName("NONE으로 목 인증을 꺼도 유효한 JWT의 실제 사용자는 유지된다")
	void noMockKeepsValidToken() throws Exception {
		Cookie cookie = new Cookie(AuthCookieManager.ACCESS_TOKEN_COOKIE,
			jwtProvider.createAccessToken(999L, Authority.USER));
		mockMvc.perform(get(AdminOnlyTestController.ME_PATH).cookie(cookie)
				.header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "NONE"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.data.userId").value(999));
	}

	@Test
	@DisplayName("NONE으로 목 인증을 꺼도 공개 API는 로그인 없이 호출할 수 있다")
	void noMockKeepsPublicEndpointAccessible() throws Exception {
		mockMvc.perform(get("/api/health").header(MockAuthenticationFilter.MOCK_ROLE_HEADER, "NONE"))
			.andExpect(status().isOk());
	}

	private List<Posting> seedPostings() {
		return seedPostings(SeedFixtures.POSTING_TITLE);
	}

	private List<Posting> seedPostings(String title) {
		Member membership = memberRepository.findAllByUserIdAndLeftAtIsNull(userId(MockRole.OPERATOR)).getFirst();
		return postingRepository
			.findAllByOrganizationAndStatusInOrderByCreatedAtDesc(membership.getOrganization(),
				List.of(PostingStatus.values()))
			.stream()
			.filter(posting -> title.equals(posting.getTitle()))
			.toList();
	}

	private Long userId(MockRole role) {
		return userRepository.findByPhone(role.getPhone()).orElseThrow().getId();
	}

}
