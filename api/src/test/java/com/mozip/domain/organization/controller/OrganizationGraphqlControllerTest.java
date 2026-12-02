package com.mozip.domain.organization.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.graphql.execution.ErrorType;
import org.springframework.graphql.test.tester.HttpGraphQlTester;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.OrganizationTestFixtures;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationEmailVerificationCodeRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class OrganizationGraphqlControllerTest {

	private static final String CREATE = """
		mutation($input: CreateOrganizationInput!) {
			createOrganization(input: $input) {
				id name type councilLevel scope noTeam reviewStatus proofLink proofFileUrl
				school { id name }
				members { role user { id name } team { id } }
				teams { id }
			}
		}
		""";

	private static final String UPDATE = """
		mutation($id: ID!, $input: UpdateOrganizationInput!) {
			updateOrganization(id: $id, input: $input) {
				id tagline logoUrl keywords fields
				links { type url }
			}
		}
		""";

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private TeamRepository teamRepository;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private FileService fileService;

	@Autowired
	private OrganizationEmailVerificationCodeRepository emailCodeRepository;

	@Autowired
	private StringRedisTemplate redisTemplate;

	private static final String ME = """
		{
			me {
				id name lastRole
				memberships { role organization { id name school { name } } team { id } }
			}
		}
		""";

	private static final String MEMBERS = """
		query($organizationId: ID!) {
			members(organizationId: $organizationId) {
				id role user { id name school { name } } team { id organization { name } } createdAt
				organization { name school { name } }
			}
		}
		""";

	private static final String REMOVE = """
		mutation($memberId: ID!) {
			removeMember(memberId: $memberId)
		}
		""";

	@Test
	@DisplayName("단체를 만들면 me의 memberships에 나오고, 심사 전 상세는 소속 운영진만 볼 수 있다")
	void createThenListThenDetail() {
		User user = saveUser();
		School school = schoolRepository.save(School.create("테스트대학교", null));
		HttpGraphQlTester asUser = asUser(user);

		String organizationId = asUser.document(CREATE)
			.variable("input", registration(
				"name", "총학생회",
				"type", "STUDENT_COUNCIL",
				"councilLevel", "COLLEGE",
				"scope", "CAMPUS",
				"schoolId", school.getId().toString(),
				"proofLink", "https://example.com/proof"))
			.execute()
			.path("createOrganization.reviewStatus").entity(String.class).isEqualTo("PENDING")
			.path("createOrganization.noTeam").entity(Boolean.class).isEqualTo(false)
			.path("createOrganization.school.name").entity(String.class).isEqualTo("테스트대학교")
			.path("createOrganization.members[0].role").entity(String.class).isEqualTo("REPRESENTATIVE")
			.path("createOrganization.members[0].user.id").entity(String.class).isEqualTo(user.getId().toString())
			.path("createOrganization.members[0].team").valueIsNull()
			.path("createOrganization.teams").entityList(Object.class).hasSize(0)
			.path("createOrganization.id").entity(String.class).get();

		asUser.document(ME)
			.execute()
			.path("me.id").entity(String.class).isEqualTo(user.getId().toString())
			.path("me.lastRole").entity(String.class).isEqualTo("APPLICANT")
			.path("me.memberships[*].organization.id").entityList(String.class).containsExactly(organizationId)
			.path("me.memberships[0].role").entity(String.class).isEqualTo("REPRESENTATIVE")
			.path("me.memberships[0].organization.school.name").entity(String.class).isEqualTo("테스트대학교")
			.path("me.memberships[0].team").valueIsNull();

		asUser.document("query($id: ID!) { organization(id: $id) { name councilLevel school { name } proofLink } }")
			.variable("id", organizationId)
			.execute()
			.path("organization.name").entity(String.class).satisfies(name -> assertThat(name).startsWith("총학생회 "))
			.path("organization.councilLevel").entity(String.class).isEqualTo("COLLEGE")
			.path("organization.school.name").entity(String.class).isEqualTo("테스트대학교")
			.path("organization.proofLink").entity(String.class).isEqualTo("https://example.com/proof");

		graphQlTester.document("query($id: ID!) { organization(id: $id) { id } }")
			.variable("id", organizationId)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "ORG_404"));
	}

	@Test
	@DisplayName("승인된 단체 상세는 로그인 없이 볼 수 있지만 증빙은 null이고 운영진 명단은 COMMON_403이다")
	void anonymousSeesPublicFieldsOnly() {
		User user = saveUser();
		String organizationId = createOrganization(asUser(user));
		approve(organizationId);

		graphQlTester.document("query($id: ID!) { organization(id: $id) { name proofLink proofFileUrl } }")
			.variable("id", organizationId)
			.execute()
			.path("organization.name").entity(String.class).satisfies(name -> assertThat(name).startsWith("동아리 "))
			.path("organization.proofLink").valueIsNull()
			.path("organization.proofFileUrl").valueIsNull();

		graphQlTester.document("query($id: ID!) { organization(id: $id) { name members { user { phone } } } }")
			.variable("id", organizationId)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));

		asUser(saveUser()).document("query($id: ID!) { organization(id: $id) { members { id } } }")
			.variable("id", organizationId)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));
	}

	@Test
	@DisplayName("운영진 명단과 팀에서 단체, 학교까지 중첩해 조회해도 LAZY 예외 없이 응답한다")
	void nestedFieldsResolve() {
		User user = saveUser();
		School school = schoolRepository.save(School.create("중첩대학교", null));
		jdbcTemplate.update("update users set school_id = ? where id = ?", school.getId(), user.getId());
		HttpGraphQlTester asUser = asUser(user);
		String organizationId = createOrganization(asUser);
		jdbcTemplate.update("insert into teams (organization_id, name, created_at, updated_at) values (?, '기획', now(), now())",
			Long.valueOf(organizationId));

		asUser.document("""
				query($id: ID!) {
					organization(id: $id) {
						members { organization { name school { name } } user { school { name } } team { id } }
						teams { name organization { name school { name } } }
					}
				}
				""")
			.variable("id", organizationId)
			.execute()
			.errors().verify()
			.path("organization.members[0].organization.name").entity(String.class).satisfies(name -> assertThat(name).startsWith("동아리 "))
			.path("organization.members[0].user.school.name").entity(String.class).isEqualTo("중첩대학교")
			.path("organization.teams[0].organization.name").entity(String.class).satisfies(name -> assertThat(name).startsWith("동아리 "));
	}

	@Test
	@DisplayName("운영진이 프로필을 수정하면 승인된 단체 상세에 키워드/분야/링크가 나오고, 다른 회원은 COMMON_403이다")
	void updateThenDetail() {
		User user = saveUser();
		HttpGraphQlTester asUser = asUser(user);
		String organizationId = asUser.document(CREATE)
			.variable("input", registration("name", "모집 동아리", "type", "CLUB", "scope", "UNION"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		Map<String, Object> input = Map.of(
			"tagline", "함께 만드는 모집 플랫폼",
			"fields", List.of("IT_DEV", "DESIGN_MEDIA"),
			"keywords", List.of("개발", "디자인"),
			"links", List.of("instagram.com/mozip", "https://mozip.kr"));

		asUser.document(UPDATE)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.path("updateOrganization.tagline").entity(String.class).isEqualTo("함께 만드는 모집 플랫폼")
			.path("updateOrganization.logoUrl").valueIsNull()
			.path("updateOrganization.keywords").entityList(String.class).containsExactly("개발", "디자인")
			.path("updateOrganization.fields").entityList(String.class).containsExactly("IT_DEV", "DESIGN_MEDIA")
			.path("updateOrganization.links[0].type").entity(String.class).isEqualTo("INSTAGRAM")
			.path("updateOrganization.links[0].url").entity(String.class).isEqualTo("https://instagram.com/mozip")
			.path("updateOrganization.links[1].type").entity(String.class).isEqualTo("WEBSITE");

		// 승인된 단체여야 로그인 없이 상세와 자동완성에 나옴
		approve(organizationId);
		graphQlTester.document("query($id: ID!) { organization(id: $id) { tagline keywords } }")
			.variable("id", organizationId)
			.execute()
			.path("organization.tagline").entity(String.class).isEqualTo("함께 만드는 모집 플랫폼")
			.path("organization.keywords").entityList(String.class).containsExactly("개발", "디자인");

		asUser.document("query($prefix: String!) { keywordSuggestions(prefix: $prefix) }")
			.variable("prefix", "디")
			.execute()
			.path("keywordSuggestions").entityList(String.class).contains("디자인");

		asUser(saveUser()).document(UPDATE)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getErrorType()).isEqualTo(ErrorType.FORBIDDEN);
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403");
			});
	}

	@Test
	@DisplayName("기존 자동완성 API로 IT 이외 직무와 영문 직무도 조회한다")
	void suggestsJobKeywordsThroughGraphql() {
		asUser(saveUser()).document("""
			query {
				it: keywordSuggestions(prefix: "백엔드")
				medical: keywordSuggestions(prefix: "간호")
				english: keywordSuggestions(prefix: "java")
			}
			""")
			.execute()
			.path("it").entityList(String.class).contains("백엔드/서버개발")
			.path("medical").entityList(String.class).contains("간호사")
			.path("english").entityList(String.class).contains("Java", "Javascript");
	}

	@Test
	@DisplayName("키워드가 10개를 넘으면 COMMON_400과 피그마 문구의 fieldErrors로 응답한다")
	void tooManyKeywords() {
		User user = saveUser();
		HttpGraphQlTester asUser = asUser(user);
		String organizationId = asUser.document(CREATE)
			.variable("input", registration("name", "모집 동아리", "type", "CLUB", "scope", "UNION"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		List<String> keywords = IntStream.rangeClosed(1, 11).mapToObj(i -> "키워드" + i).toList();

		asUser.document(UPDATE)
			.variable("id", organizationId)
			.variable("input", Map.of(
				"tagline", "소개",
				"fields", List.of("ETC"),
				"keywords", keywords,
				"links", List.of("https://mozip.kr")))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.singleElement()
					.hasFieldOrPropertyWithValue("field", "input.keywords")
					.hasFieldOrPropertyWithValue("message", "키워드는 최대 10개까지 등록 가능해요");
			});
	}

	@Test
	@DisplayName("없는 단체 id면 ORG_404다")
	void organizationNotFound() {
		graphQlTester.document("{ organization(id: \"" + Long.MAX_VALUE + "\") { id } }")
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getErrorType()).isEqualTo(ErrorType.NOT_FOUND);
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "ORG_404");
			});
	}

	@Test
	@DisplayName("운영진 목록은 대표자 먼저 나오고, 대표자가 운영진을 내보내면 목록과 me.memberships에서 빠진다")
	void membersThenRemove() {
		User representative = saveUser();
		User operator = saveUser();
		HttpGraphQlTester asRepresentative = asUser(representative);
		HttpGraphQlTester asOperator = asUser(operator);
		String organizationId = asRepresentative.document(CREATE)
			.variable("input", registration("name", "모집 동아리", "type", "CLUB", "scope", "UNION"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		Organization organization = organizationRepository.findById(Long.valueOf(organizationId)).orElseThrow();
		Member operatorMember = memberRepository.save(Member.create(organization, operator, null, MemberRole.OPERATOR));

		asOperator.document(MEMBERS)
			.variable("organizationId", organizationId)
			.execute()
			.path("members").entityList(Object.class).hasSize(2)
			.path("members[0].role").entity(String.class).isEqualTo("REPRESENTATIVE")
			.path("members[0].user.id").entity(String.class).isEqualTo(representative.getId().toString())
			.path("members[1].id").entity(String.class).isEqualTo(operatorMember.getId().toString())
			.path("members[1].team").valueIsNull()
			.path("members[1].organization.name").entity(String.class).satisfies(name -> assertThat(name).startsWith("모집 동아리 "));

		asUser(saveUser()).document(MEMBERS)
			.variable("organizationId", organizationId)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));

		asOperator.document(REMOVE)
			.variable("memberId", operatorMember.getId().toString())
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));

		asRepresentative.document(REMOVE)
			.variable("memberId", operatorMember.getId().toString())
			.execute()
			.path("removeMember").entity(Boolean.class).isEqualTo(true);

		asRepresentative.document(MEMBERS)
			.variable("organizationId", organizationId)
			.execute()
			.path("members").entityList(Object.class).hasSize(1);
		asOperator.document(ME)
			.execute()
			.path("me.memberships").entityList(Object.class).hasSize(0);
	}

	@Test
	@DisplayName("대표자 본인은 내보낼 수 없고(MEMBER_409 REPRESENTATIVE), 없는 운영진이면 MEMBER_404다")
	void removeRepresentativeOrUnknown() {
		User representative = saveUser();
		HttpGraphQlTester asRepresentative = asUser(representative);
		String organizationId = asRepresentative.document(CREATE)
			.variable("input", registration("name", "모집 동아리", "type", "CLUB", "scope", "UNION"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		String representativeMemberId = asRepresentative.document(MEMBERS)
			.variable("organizationId", organizationId)
			.execute()
			.path("members[0].id").entity(String.class).get();

		asRepresentative.document(REMOVE)
			.variable("memberId", representativeMemberId)
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getErrorType()).isEqualTo(ErrorType.BAD_REQUEST);
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "MEMBER_409");
				assertThat(errors.getFirst().getExtensions()).containsEntry("reason", "REPRESENTATIVE");
			});

		asRepresentative.document(REMOVE)
			.variable("memberId", String.valueOf(Long.MAX_VALUE))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getErrorType()).isEqualTo(ErrorType.NOT_FOUND);
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "MEMBER_404");
			});
	}

	@Test
	@DisplayName("me는 로그인이 필요하다")
	void meRequiresLogin() {
		graphQlTester.document("{ me { id } }")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("학생회는 세부 구분 없이 만들 수 있고 councilLevel은 null이다")
	void councilLevelOptional() {
		asUser(saveUser()).document(CREATE)
			.variable("input", registration("name", "총학생회", "type", "STUDENT_COUNCIL", "scope", "UNION"))
			.execute()
			.errors().verify()
			.path("createOrganization.councilLevel").valueIsNull();
	}

	@Test
	@DisplayName("이름이 비어 있으면 COMMON_400과 fieldErrors로 응답한다")
	void blankName() {
		asUser(saveUser()).document(CREATE)
			.variable("input", registration("name", " ", "type", "CLUB", "scope", "UNION"))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.singleElement()
					.hasFieldOrPropertyWithValue("field", "input.name");
			});
	}

	@Test
	@DisplayName("팀을 저장하고 그 팀으로 초대하면, 초대받은 회원이 코드로 수락해 그 팀 운영진이 된다. 공용 링크는 url을 붙여 준다")
	void saveTeamsThenInviteThenAccept() {
		User representative = saveUser();
		User invitee = saveUser();
		HttpGraphQlTester asRepresentative = asUser(representative);
		String organizationId = asRepresentative.document(CREATE)
			.variable("input", registration("name", "초대 동아리", "type", "CLUB", "scope", "UNION"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();

		String teamId = asRepresentative.document("""
				mutation($organizationId: ID!, $teams: [TeamInput!]!) {
					saveTeams(organizationId: $organizationId, teams: $teams) { id name sortOrder }
				}
				""")
			.variable("organizationId", organizationId)
			.variable("teams", List.of(Map.of("name", "기획팀"), Map.of("name", "디자인팀")))
			.execute()
			.path("saveTeams[*].name").entityList(String.class).containsExactly("기획팀", "디자인팀")
			.path("saveTeams[1].sortOrder").entity(Integer.class).isEqualTo(1)
			.path("saveTeams[1].id").entity(String.class).get();

		String code = asRepresentative.document("""
				mutation($organizationId: ID!, $contact: String!, $teamId: ID) {
					inviteMember(organizationId: $organizationId, contact: $contact, teamId: $teamId) {
						status inviteeContact team { name } code
					}
				}
				""")
			.variable("organizationId", organizationId)
			.variable("contact", invitee.getPhone())
			.variable("teamId", teamId)
			.execute()
			.path("inviteMember.status").entity(String.class).isEqualTo("PENDING")
			.path("inviteMember.team.name").entity(String.class).isEqualTo("디자인팀")
			.path("inviteMember.code").entity(String.class).get();

		asUser(invitee).document("""
				mutation($code: String!) {
					acceptInvitation(code: $code) { role team { name } organization { id } user { id } }
				}
				""")
			.variable("code", code)
			.execute()
			.path("acceptInvitation.role").entity(String.class).isEqualTo("OPERATOR")
			.path("acceptInvitation.team.name").entity(String.class).isEqualTo("디자인팀")
			.path("acceptInvitation.organization.id").entity(String.class).isEqualTo(organizationId)
			.path("acceptInvitation.user.id").entity(String.class).isEqualTo(invitee.getId().toString());

		String token = asRepresentative.document("""
				mutation($organizationId: ID!) { createInviteLink(organizationId: $organizationId) { token url } }
				""")
			.variable("organizationId", organizationId)
			.execute()
			.path("createInviteLink.token").entity(String.class).get();
		asRepresentative.document("""
				mutation($organizationId: ID!) { createInviteLink(organizationId: $organizationId) { url } }
				""")
			.variable("organizationId", organizationId)
			.execute()
			.path("createInviteLink.url").entity(String.class).isEqualTo("https://mo-zip.com/invite/" + token);
	}

	@Test
	@DisplayName("대표자 인수를 요청하고 대상이 수락하면 from은 OPERATOR, to는 REPRESENTATIVE로 응답한다")
	void representativeTransfer() {
		User representative = saveUser();
		User operator = saveUser();
		HttpGraphQlTester asRepresentative = asUser(representative);
		String organizationId = asRepresentative.document(CREATE)
			.variable("input", registration("name", "인수 동아리", "type", "CLUB", "scope", "UNION"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		Organization organization = organizationRepository.findById(Long.valueOf(organizationId)).orElseThrow();
		Team team = teamRepository.save(Team.create(organization, "기획팀", 0));
		Member operatorMember = memberRepository.save(Member.create(organization, operator, team, MemberRole.OPERATOR));
		String fields = "id status organization { name } from { role user { name } team { name } } "
			+ "to { role user { id name } team { name } }";

		String transferId = asRepresentative.document(
				"mutation($memberId: ID!) { requestRepresentativeTransfer(memberId: $memberId) { " + fields + " } }")
			.variable("memberId", operatorMember.getId().toString())
			.execute()
			.path("requestRepresentativeTransfer.status").entity(String.class).isEqualTo("PENDING")
			.path("requestRepresentativeTransfer.organization.name").entity(String.class).satisfies(name -> assertThat(name).startsWith("인수 동아리 "))
			.path("requestRepresentativeTransfer.from.user.name").entity(String.class).isEqualTo("테스트")
			.path("requestRepresentativeTransfer.to.user.id").entity(String.class).isEqualTo(operator.getId().toString())
			.path("requestRepresentativeTransfer.to.team.name").entity(String.class).isEqualTo("기획팀")
			.path("requestRepresentativeTransfer.id").entity(String.class).get();

		asUser(operator).document(
				"mutation($id: ID!) { respondRepresentativeTransfer(id: $id, accept: true) { " + fields + " } }")
			.variable("id", transferId)
			.execute()
			.path("respondRepresentativeTransfer.status").entity(String.class).isEqualTo("APPROVED")
			.path("respondRepresentativeTransfer.from.role").entity(String.class).isEqualTo("OPERATOR")
			.path("respondRepresentativeTransfer.to.role").entity(String.class).isEqualTo("REPRESENTATIVE");

		asUser(operator).document(MEMBERS)
			.variable("organizationId", organizationId)
			.execute()
			.path("members[0].user.id").entity(String.class).isEqualTo(operator.getId().toString())
			.path("members[0].role").entity(String.class).isEqualTo("REPRESENTATIVE");
	}

	private String createOrganization(HttpGraphQlTester asUser) {
		return asUser.document(CREATE)
			.variable("input", registration("name", "동아리", "type", "CLUB", "scope", "UNION",
				"proofLink", "https://example.com/proof"))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
	}

	// 심사 승인 API가 아직 없어 상태만 직접 바꿈
	private void approve(String organizationId) {
		jdbcTemplate.update("update organizations set review_status = 'APPROVED' where id = ?",
			Long.valueOf(organizationId));
	}

	@Test
	@DisplayName("초대와 수락 응답에서 회원의 학교까지 조회해도 LAZY 예외 없이 응답한다")
	void invitationNestedUserSchool() {
		School school = schoolRepository.save(School.create("초대대학교", null));
		User representative = saveUser();
		User invitee = saveUser();
		jdbcTemplate.update("update users set school_id = ? where id in (?, ?)", school.getId(),
			representative.getId(), invitee.getId());
		HttpGraphQlTester asRepresentative = asUser(representative);
		String organizationId = createOrganization(asRepresentative);

		String code = asRepresentative.document("""
				mutation($organizationId: ID!, $contact: String!) {
					inviteMember(organizationId: $organizationId, contact: $contact) {
						code inviter { school { name } } invitee { school { name } }
					}
				}
				""")
			.variable("organizationId", organizationId)
			.variable("contact", invitee.getPhone())
			.execute()
			.errors().verify()
			.path("inviteMember.inviter.school.name").entity(String.class).isEqualTo("초대대학교")
			.path("inviteMember.invitee.school.name").entity(String.class).isEqualTo("초대대학교")
			.path("inviteMember.code").entity(String.class).get();

		asUser(invitee).document("mutation($code: String!) { acceptInvitation(code: $code) { user { school { name } } } }")
			.variable("code", code)
			.execute()
			.errors().verify()
			.path("acceptInvitation.user.school.name").entity(String.class).isEqualTo("초대대학교");
	}

	@Test
	@DisplayName("초대받은 회원이 거절하면 DECLINED, 운영진이 취소하면 CANCELED로 응답하고 처리된 초대는 MEMBER_409다")
	void declineAndCancelInvitation() {
		User representative = saveUser();
		User invitee = saveUser();
		HttpGraphQlTester asRepresentative = asUser(representative);
		String organizationId = createOrganization(asRepresentative);
		String invite = """
			mutation($organizationId: ID!, $contact: String!) {
				inviteMember(organizationId: $organizationId, contact: $contact) { id code }
			}
			""";
		String cancel = "mutation($invitationId: ID!) { cancelInvitation(invitationId: $invitationId) { id status } }";

		String code = asRepresentative.document(invite)
			.variable("organizationId", organizationId)
			.variable("contact", invitee.getPhone())
			.execute()
			.path("inviteMember.code").entity(String.class).get();
		asUser(invitee).document("mutation($code: String!) { declineInvitation(code: $code) { status invitee { id } } }")
			.variable("code", code)
			.execute()
			.path("declineInvitation.status").entity(String.class).isEqualTo("DECLINED")
			.path("declineInvitation.invitee.id").entity(String.class).isEqualTo(invitee.getId().toString());

		String invitationId = asRepresentative.document(invite)
			.variable("organizationId", organizationId)
			.variable("contact", invitee.getPhone())
			.execute()
			.path("inviteMember.id").entity(String.class).get();
		asUser(invitee).document(cancel)
			.variable("invitationId", invitationId)
			.execute()
			.errors()
			.expect(e -> e.getErrorType() == ErrorType.FORBIDDEN && "COMMON_403".equals(e.getExtensions().get("code")));
		asRepresentative.document(cancel)
			.variable("invitationId", invitationId)
			.execute()
			.path("cancelInvitation.status").entity(String.class).isEqualTo("CANCELED");
		asRepresentative.document(cancel)
			.variable("invitationId", invitationId)
			.execute()
			.errors()
			.expect(e -> "MEMBER_409".equals(e.getExtensions().get("code"))
				&& "ALREADY_HANDLED".equals(e.getExtensions().get("reason")));
	}

	@Test
	@DisplayName("증빙 링크가 http, https 주소가 아니면 COMMON_400이다")
	void proofLinkMustBeHttp() {
		asUser(saveUser()).document(CREATE)
			.variable("input", registration("name", "동아리", "type", "CLUB", "scope", "UNION",
				"proofLink", "javascript:alert(1)"))
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400"));
	}

	@Test
	@DisplayName("증빙 파일 fileKey로 등록하면 운영진에게는 presigned GET URL로, 그 외에는 null로 보인다")
	void createOrganizationWithProofFileKeyPresignsForOperatorOnly() {
		String fileKey = "org-proof/2026/02/proof.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(2048L);
		when(fileService.presignGet(fileKey)).thenReturn("https://presigned.example/proof.pdf");
		User user = saveUser();

		String organizationId = asUser(user).document(CREATE)
			.variable("input", registration("name", "증빙 단체", "type", "CLUB", "scope", "UNION",
				"proofFileKey", fileKey))
			.execute()
			.path("createOrganization.proofFileUrl").entity(String.class)
			.isEqualTo("https://presigned.example/proof.pdf")
			.path("createOrganization.id").entity(String.class).get();
		approve(organizationId);

		graphQlTester.document("query($id: ID!) { organization(id: $id) { proofFileUrl } }")
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileUrl").valueIsNull();
	}

	@Test
	@DisplayName("증빙 파일 키는 소속 운영진에게만 보이고, 예전 URL만 있는 데이터는 null이다")
	void proofFileKeyVisibleToOperatorOnly() {
		String fileKey = "org-proof/2026/02/visible.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(2048L);
		User user = saveUser();
		HttpGraphQlTester asUser = asUser(user);

		String organizationId = asUser.document(CREATE)
			.variable("input", registration("name", "증빙 단체", "type", "CLUB", "scope", "UNION",
				"proofFileKey", fileKey))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		approve(organizationId);

		String query = "query($id: ID!) { organization(id: $id) { proofFileKey } }";
		asUser.document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileKey").entity(String.class).isEqualTo(fileKey);

		graphQlTester.document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileKey").valueIsNull();

		asUser(saveUser()).document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileKey").valueIsNull();

		jdbcTemplate.update(
			"update organizations set proof_file_url = 'https://legacy.example/proof.pdf', proof_file_key = null where id = ?",
			Long.valueOf(organizationId));
		asUser.document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileKey").valueIsNull();
	}

	@Test
	@DisplayName("재등록 때 조회한 proofFileKey를 그대로 다시 보내면 증빙 파일이 유지된다")
	void resubmitWithSameProofFileKeyKeepsFile() {
		String fileKey = "org-proof/2026/02/resubmit.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(2048L);
		when(fileService.presignGet(fileKey)).thenReturn("https://presigned.example/resubmit.pdf");
		User user = saveUser();
		HttpGraphQlTester asUser = asUser(user);

		String organizationId = asUser.document(CREATE)
			.variable("input", registration("name", "재등록 단체", "type", "CLUB", "scope", "UNION",
				"proofFileKey", fileKey))
			.execute()
			.path("createOrganization.id").entity(String.class).get();
		Organization organization = organizationRepository.findById(Long.valueOf(organizationId)).orElseThrow();
		organization.reject("증빙 자료가 확인되지 않습니다.");
		organizationRepository.save(organization);

		String fetchedFileKey = asUser.document("query($id: ID!) { organization(id: $id) { proofFileKey } }")
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileKey").entity(String.class).get();
		assertThat(fetchedFileKey).isEqualTo(fileKey);

		String resubmit = """
			mutation($id: ID!, $input: ResubmitOrganizationInput!) {
				resubmitOrganization(id: $id, input: $input) { reviewStatus proofFileKey proofFileUrl }
			}
			""";
		Map<String, Object> input = Map.of("name", organization.getName(), "type", "CLUB", "scope", "UNION",
			"proofFileKey", fetchedFileKey, "email", organization.getEmail());

		asUser.document(resubmit)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.errors().verify()
			.path("resubmitOrganization.reviewStatus").entity(String.class).isEqualTo("PENDING")
			.path("resubmitOrganization.proofFileKey").entity(String.class).isEqualTo(fileKey)
			.path("resubmitOrganization.proofFileUrl").entity(String.class).isEqualTo("https://presigned.example/resubmit.pdf");
	}

	@Test
	@DisplayName("proofFileKey가 없으면 레거시 proof_file_url이 DB에 있어도 proofFileUrl은 null이다 (만료 가능성이 있어 더는 읽지 않음)")
	void proofFileUrlNeverFallsBackToLegacyColumn() {
		User user = saveUser();
		String organizationId = createOrganization(asUser(user));
		approve(organizationId);
		jdbcTemplate.update("update organizations set proof_file_url = ? where id = ?",
			"https://legacy.example/old-proof.pdf", Long.valueOf(organizationId));

		asUser(user).document("query($id: ID!) { organization(id: $id) { proofFileUrl } }")
			.variable("id", organizationId)
			.execute()
			.path("organization.proofFileUrl").valueIsNull();
	}

	@Test
	@DisplayName("재등록하면 DB에 남아있던 레거시 proof_file_url도 같이 정리된다")
	void resubmitClearsLegacyProofFileUrlColumn() {
		User user = saveUser();
		HttpGraphQlTester asUser = asUser(user);
		String organizationId = createOrganization(asUser);
		Organization organization = organizationRepository.findById(Long.valueOf(organizationId)).orElseThrow();
		organization.reject("증빙 자료가 확인되지 않습니다.");
		organizationRepository.save(organization);
		jdbcTemplate.update("update organizations set proof_file_url = ? where id = ?",
			"https://legacy.example/old-proof.pdf", Long.valueOf(organizationId));

		String resubmit = """
			mutation($id: ID!, $input: ResubmitOrganizationInput!) {
				resubmitOrganization(id: $id, input: $input) { reviewStatus }
			}
			""";
		Map<String, Object> input = Map.of("name", organization.getName(), "type", "CLUB", "scope", "UNION",
			"email", organization.getEmail());

		asUser.document(resubmit)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.errors().verify()
			.path("resubmitOrganization.reviewStatus").entity(String.class).isEqualTo("PENDING");

		String proofFileUrlColumn = jdbcTemplate.queryForObject(
			"select proof_file_url from organizations where id = ?", String.class, Long.valueOf(organizationId));
		assertThat(proofFileUrlColumn).isNull();
	}

	@Test
	@DisplayName("다른 purpose로 발급받은 fileKey로 등록하면 COMMON_400이다")
	void createOrganizationRejectsProofFileKeyWithWrongPrefix() {
		asUser(saveUser()).document(CREATE)
			.variable("input", registration("name", "동아리", "type", "CLUB", "scope", "UNION",
				"proofFileKey", "application-attachment/2026/02/a.pdf"))
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400"));
	}

	@Test
	@DisplayName("메일 인증번호를 요청해 확인하면 그 메일로 단체를 만들 수 있고, 같은 이름은 더 이상 쓸 수 없다")
	void verifyEmailThenCreate() {
		HttpGraphQlTester asUser = asUser(saveUser());
		String email = OrganizationTestFixtures.randomEmail();
		String name = OrganizationTestFixtures.randomName();

		asUser.document("query($name: String!) { organizationNameAvailable(name: $name) }")
			.variable("name", name)
			.execute()
			.path("organizationNameAvailable").entity(Boolean.class).isEqualTo(true);
		asUser.document("mutation($email: String!) { requestOrganizationEmailVerification(email: $email) }")
			.variable("email", " " + email.toUpperCase() + " ")
			.execute()
			.path("requestOrganizationEmailVerification").entity(Boolean.class).isEqualTo(true);
		asUser.document("mutation($email: String!) { requestOrganizationEmailVerification(email: $email) }")
			.variable("email", email)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "ORG_429"));

		String verify = "mutation($email: String!, $code: String!) { verifyOrganizationEmail(email: $email, code: $code) }";
		asUser.document(verify)
			.variable("email", email)
			.variable("code", "wrong")
			.execute()
			.path("verifyOrganizationEmail").entity(Boolean.class).isEqualTo(false);
		String code = redisTemplate.opsForValue().get("organization:verify:code:" + email);
		asUser.document(verify)
			.variable("email", email)
			.variable("code", code)
			.execute()
			.path("verifyOrganizationEmail").entity(Boolean.class).isEqualTo(true);

		asUser.document(CREATE)
			.variable("input", Map.of("name", name, "type", "CLUB", "scope", "UNION", "email", email))
			.execute()
			.errors().verify()
			.path("createOrganization.reviewStatus").entity(String.class).isEqualTo("PENDING");

		asUser.document("query($name: String!) { organizationNameAvailable(name: $name) }")
			.variable("name", " " + name.toUpperCase() + " ")
			.execute()
			.path("organizationNameAvailable").entity(Boolean.class).isEqualTo(false);
		asUser.document("mutation($email: String!) { requestOrganizationEmailVerification(email: $email) }")
			.variable("email", email)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions())
				.containsEntry("code", "ORG_409")
				.containsEntry("reason", "EMAIL_ALREADY_USED"));
	}

	@Test
	@DisplayName("메일 인증을 하지 않으면 COMMON_400 EMAIL_NOT_VERIFIED다")
	void createWithoutVerifiedEmail() {
		asUser(saveUser()).document(CREATE)
			.variable("input", Map.of("name", OrganizationTestFixtures.randomName(), "type", "CLUB", "scope", "UNION",
				"email", OrganizationTestFixtures.randomEmail()))
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions())
				.containsEntry("code", "COMMON_400")
				.containsEntry("reason", "EMAIL_NOT_VERIFIED"));
	}

	@Test
	@DisplayName("미승인된 단체를 대표자가 다시 등록하면 PENDING이 되고 rejectReason은 지워진다")
	void resubmitOrganization() {
		User user = saveUser();
		HttpGraphQlTester asUser = asUser(user);
		String organizationId = createOrganization(asUser);
		Organization organization = organizationRepository.findById(Long.valueOf(organizationId)).orElseThrow();
		organization.reject("증빙 자료가 확인되지 않습니다.");
		organizationRepository.save(organization);
		String resubmit = """
			mutation($id: ID!, $input: ResubmitOrganizationInput!) {
				resubmitOrganization(id: $id, input: $input) { name reviewStatus rejectReason proofLink }
			}
			""";
		Map<String, Object> input = Map.of("name", organization.getName(), "type", "CLUB", "scope", "UNION",
			"proofLink", "https://example.com/new", "email", organization.getEmail());

		asUser(saveUser()).document(resubmit)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));
		asUser.document(resubmit)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.errors().verify()
			.path("resubmitOrganization.reviewStatus").entity(String.class).isEqualTo("PENDING")
			.path("resubmitOrganization.rejectReason").valueIsNull()
			.path("resubmitOrganization.proofLink").entity(String.class).isEqualTo("https://example.com/new");
		asUser.document(resubmit)
			.variable("id", organizationId)
			.variable("input", input)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions())
				.containsEntry("code", "ORG_409")
				.containsEntry("reason", "NOT_REJECTED"));
	}

	@Test
	@DisplayName("승인된 단체의 운영진이 개설 안내를 확인하면 approvalNoticeSeenAt이 채워지고 외부인에게는 null이다")
	void markApprovalNoticeSeen() {
		HttpGraphQlTester asUser = asUser(saveUser());
		String organizationId = createOrganization(asUser);
		String mark = "mutation($id: ID!) { markApprovalNoticeSeen(organizationId: $id) { approvalNoticeSeenAt } }";
		String query = "query($id: ID!) { organization(id: $id) { approvalNoticeSeenAt } }";

		asUser.document(mark)
			.variable("id", organizationId)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions())
				.containsEntry("code", "ORG_409")
				.containsEntry("reason", "NOT_APPROVED"));

		approve(organizationId);
		asUser.document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.approvalNoticeSeenAt").valueIsNull();
		String seenAt = asUser.document(mark)
			.variable("id", organizationId)
			.execute()
			.errors().verify()
			.path("markApprovalNoticeSeen.approvalNoticeSeenAt").entity(String.class).get();

		assertThat(seenAt).isNotBlank();
		asUser.document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.approvalNoticeSeenAt").entity(String.class).isEqualTo(seenAt);
		asUser(saveUser()).document(query)
			.variable("id", organizationId)
			.execute()
			.path("organization.approvalNoticeSeenAt").valueIsNull();
		asUser(saveUser()).document(mark)
			.variable("id", organizationId)
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));
	}

	// 이름과 메일은 전체에서 겹치면 안 되고 커밋된 데이터가 남으므로 이름 뒤에 난수를 붙이고 인증을 마친 메일을 넣음
	private Map<String, Object> registration(Object... keyValues) {
		Map<String, Object> input = new LinkedHashMap<>();
		for (int i = 0; i < keyValues.length; i += 2) {
			input.put((String)keyValues[i], keyValues[i + 1]);
		}
		if (input.get("name") instanceof String name && !name.isBlank()) {
			input.put("name", name + " " + OrganizationTestFixtures.randomName());
		}
		String email = OrganizationTestFixtures.randomEmail();
		emailCodeRepository.markConfirmed(email);
		input.put("email", email);
		return input;
	}

	private User saveUser() {
		String phone = "0109" + String.format("%07d", ThreadLocalRandom.current().nextInt(10_000_000));
		return userRepository.save(User.create(phone, "encoded", "테스트", false, LocalDateTime.now()));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
