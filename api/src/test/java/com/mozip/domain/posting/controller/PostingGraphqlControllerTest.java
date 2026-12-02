package com.mozip.domain.posting.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.graphql.test.tester.HttpGraphQlTester;
import org.springframework.jdbc.core.JdbcTemplate;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.dto.AnswerInput;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationField;
import com.mozip.domain.organization.entity.OrganizationFieldTag;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.entity.Team;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationFieldTagRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.organization.repository.TeamRepository;
import com.mozip.domain.posting.dto.InterviewTimeRangeInput;
import com.mozip.domain.posting.dto.PositionInput;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.dto.QuestionOptionsInput;
import com.mozip.domain.posting.entity.AssignRule;
import com.mozip.domain.posting.entity.FileType;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.config.graphql.LocalDateTimeScalar;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// Position.team, Question.position처럼 @BatchMapping을 추가한 자식-자식 연관이
// 실제 GraphQL 요청에서 에러 없이 해석되는지 확인 (서비스 테스트로는 리졸버 배선을 못 잡음)
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class PostingGraphqlControllerTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private PostingService postingService;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private TeamRepository teamRepository;

	@Autowired
	private PositionRepository positionRepository;

	@Autowired
	private QuestionRepository questionRepository;

	@Autowired
	private ApplicationService applicationService;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private OrganizationFieldTagRepository organizationFieldTagRepository;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	private static final String SAVE_DRAFT = """
		mutation($organizationId: ID!, $id: ID, $input: PostingDraftInput!) {
			savePostingDraft(organizationId: $organizationId, id: $id, input: $input) {
				id
				region
			}
		}
		""";

	@Test
	@DisplayName("제목이 100자를 넘으면 COMMON_400과 fieldErrors(input.title)로 응답한다")
	void rejectsTitleOverMaxLength() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);

		asUser(operator).document(SAVE_DRAFT)
			.variable("organizationId", organization.getId())
			.variable("input", Map.of("title", "a".repeat(101)))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.singleElement()
					.hasFieldOrPropertyWithValue("field", "input.title");
			});
	}

	@Test
	@DisplayName("region이 100자를 넘으면 COMMON_500이 아니라 COMMON_400과 fieldErrors(input.region)로 응답한다")
	void rejectsRegionOverMaxLengthWith400NotServerError() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);

		asUser(operator).document(SAVE_DRAFT)
			.variable("organizationId", organization.getId())
			.variable("input", Map.of("title", "지역 검증용 공고", "region", "a".repeat(101)))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.singleElement()
					.hasFieldOrPropertyWithValue("field", "input.region");
			});
	}

	@Test
	@DisplayName("GraphQL 변수로 region에 null을 명시하면 지워지고, region 키를 생략하면 기존 값이 유지된다")
	void clearsRegionOnExplicitNullButKeepsItWhenFieldOmitted() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);

		String postingId = asUser(operator).document(SAVE_DRAFT)
			.variable("organizationId", organization.getId())
			.variable("input", Map.of("title", "지역 테스트 공고", "region", "서울"))
			.execute()
			.path("savePostingDraft.region").entity(String.class).isEqualTo("서울")
			.path("savePostingDraft.id").entity(String.class).get();

		// region 키를 생략한 요청(다른 필드만 수정)은 기존 값을 그대로 둬야 함
		asUser(operator).document(SAVE_DRAFT)
			.variable("organizationId", organization.getId())
			.variable("id", postingId)
			.variable("input", Map.of("fee", "무료"))
			.execute()
			.path("savePostingDraft.region").entity(String.class).isEqualTo("서울");

		Map<String, Object> explicitNull = new HashMap<>();
		explicitNull.put("region", null);
		asUser(operator).document(SAVE_DRAFT)
			.variable("organizationId", organization.getId())
			.variable("id", postingId)
			.variable("input", explicitNull)
			.execute()
			.path("savePostingDraft.region").valueIsNull();
	}

	@Test
	@DisplayName("포지션 모집 인원이 0이면 COMMON_400과 fieldErrors(input.positions[0].headcount)로 응답한다")
	void rejectsNonPositiveHeadcount() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);

		asUser(operator).document(SAVE_DRAFT)
			.variable("organizationId", organization.getId())
			.variable("input", Map.of("positions",
				List.of(Map.of("name", "백엔드", "headcount", 0, "sortOrder", 0))))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.singleElement()
					.hasFieldOrPropertyWithValue("field", "input.positions[0].headcount");
			});
	}

	private User saveOperator() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
		return userRepository.save(User.create(phone, "encoded", "운영진", false, LocalDateTime.now()));
	}

	private Organization saveOrganization(User operator) {
		Organization organization = organizationRepository.save(
			Organization.create("검증 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
		return organization;
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

	@Test
	@DisplayName("postings 상세에서 positions.team, questions.position을 같이 조회해도 배치 매핑으로 해석된다")
	void resolvesNestedPositionAndTeamThroughBatchMapping() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
		User operator = userRepository.save(User.create(phone, "encoded", "운영진", false, LocalDateTime.now()));
		Organization organization = organizationRepository.save(
			Organization.create("N+1 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
		Team team = teamRepository.save(Team.create(organization, "백엔드팀", 0));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("N+1 테스트 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(team.getId(), "백엔드", 1, 0))));
		Long positionId = positionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(
				List.of(new QuestionInput(positionId, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());

		graphQlTester.document("""
			query($id: ID!) {
				posting(id: $id) {
					positions { id team { id name } }
					questions { id position { id } }
				}
			}
			""")
			.variable("id", posting.getId())
			.execute()
			.path("posting.positions[0].team.id").entity(String.class).isEqualTo(String.valueOf(team.getId()))
			.path("posting.positions[0].team.name").entity(String.class).isEqualTo("백엔드팀")
			.path("posting.questions[0].position.id").entity(String.class).isEqualTo(String.valueOf(positionId));
	}

	@Test
	@DisplayName("postings는 카드의 organization, positions을 배치 매핑으로 채워서 돌려준다")
	void postingsResolvesCardOrganizationAndPositionsThroughBatchMapping() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("카드 조회용 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());

		graphQlTester.document("""
			query($filter: PostingFilter) {
				postings(filter: $filter) {
					items {
						id
						organization { id name }
						thumbnailUrl
						positions { id name }
						scrapCount
						scrapped
					}
					totalCount
				}
			}
			""")
			.variable("filter", Map.of("keyword", "카드 조회용"))
			.execute()
			.path("postings.items[0].id").entity(String.class).isEqualTo(String.valueOf(posting.getId()))
			.path("postings.items[0].organization.id").entity(String.class).isEqualTo(String.valueOf(organization.getId()))
			.path("postings.items[0].positions[0].name").entity(String.class).isEqualTo("백엔드")
			.path("postings.items[0].thumbnailUrl").valueIsNull()
			.path("postings.items[0].scrapCount").entity(Integer.class).isEqualTo(0)
			.path("postings.items[0].scrapped").entity(Boolean.class).isEqualTo(false);
	}

	@Test
	@DisplayName("postings는 filter의 scopes, fields가 GraphQL enum 값으로도 정상 적용된다")
	void postingsFiltersByScopesAndFieldsAsGraphqlEnums() {
		User operator = saveOperator();
		Organization matching = organizationRepository.save(
			Organization.create("필터 일치 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.UNION, null, true, null, null));
		memberRepository.save(Member.create(matching, operator, null, MemberRole.REPRESENTATIVE));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(matching, OrganizationField.IT_DEV));
		Organization notMatching = organizationRepository.save(
			Organization.create("필터 불일치 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(notMatching, operator, null, MemberRole.REPRESENTATIVE));
		organizationFieldTagRepository.save(OrganizationFieldTag.create(notMatching, OrganizationField.IT_DEV));

		Posting matchingPosting = postingService.saveDraft(operator.getId(), matching.getId(), null,
			basicInput("필터 일치 공고"));
		postingService.saveDraft(operator.getId(), matching.getId(), matchingPosting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), matching.getId(), matchingPosting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), matchingPosting.getId());

		Posting notMatchingPosting = postingService.saveDraft(operator.getId(), notMatching.getId(), null,
			basicInput("필터 불일치 공고"));
		postingService.saveDraft(operator.getId(), notMatching.getId(), notMatchingPosting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), notMatching.getId(), notMatchingPosting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), notMatchingPosting.getId());

		graphQlTester.document("""
			query($filter: PostingFilter) {
				postings(filter: $filter) {
					items { id title }
					totalCount
				}
			}
			""")
			.variable("filter", Map.of("scopes", List.of("UNION"), "fields", List.of("IT_DEV")))
			.execute()
			.path("postings.items[0].title").entity(String.class).isEqualTo("필터 일치 공고")
			.path("postings.totalCount").entity(Integer.class).isEqualTo(1);
	}

	@Test
	@DisplayName("organizationPostings는 postings와 totalCount를 함께 반환하고, 그 단체 운영진이 아니면 COMMON_403이다")
	void organizationPostingsReturnsPostingsWithTotalCount() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);
		postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("운영진 홈 조회용 공고"));

		graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE,
				jwtProvider.createAccessToken(operator.getId(), Authority.USER)))
			.build()
			.document("""
				query($organizationId: ID!) {
					organizationPostings(organizationId: $organizationId) {
						postings { id title }
						totalCount
					}
				}
				""")
			.variable("organizationId", organization.getId())
			.execute()
			.path("organizationPostings.postings[0].title").entity(String.class).isEqualTo("운영진 홈 조회용 공고")
			.path("organizationPostings.totalCount").entity(Integer.class).isEqualTo(1);

		User other = saveOperator();
		asUser(other).document("""
			query($organizationId: ID!) {
				organizationPostings(organizationId: $organizationId) {
					totalCount
				}
			}
			""")
			.variable("organizationId", organization.getId())
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_403"));
	}

	@Test
	@DisplayName("closedSlots를 생략해서 저장해도 interviewTimeRanges 조회가 non-null 에러 없이 빈 배열을 돌려준다")
	void closedSlotsDefaultsToEmptyListWhenOmitted() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("closedSlots 테스트 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterview(true, 20, 5, AssignRule.SAME_TEAM, 1, 2,
				List.of(new InterviewTimeRangeInput(null, LocalDate.now().plusDays(3), LocalTime.of(10, 0),
					LocalTime.of(12, 0), null))));
		postingService.publish(operator.getId(), posting.getId());

		graphQlTester.document("""
			query($id: ID!) {
				posting(id: $id) {
					interviewTimeRanges { closedSlots }
				}
			}
			""")
			.variable("id", posting.getId())
			.execute()
			.path("posting.interviewTimeRanges[0].closedSlots").entityList(String.class).isEqualTo(List.of());
	}

	@Test
	@DisplayName("posting 조회는 발표 예정일과 FILE_LINK 문항의 acceptFile/acceptLink/fileTypes를 그대로 돌려준다")
	void postingReturnsResultScheduleAndFileLinkOptions() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);
		// DB 컬럼이 timestamp(6)이라 나노초까지 있는 LocalDateTime.now()는 저장 후 비교 시 어긋나므로 초 단위로 맞춤
		LocalDateTime recruitEndAt = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).plusDays(7);
		LocalDateTime docResultScheduledAt = recruitEndAt.plusDays(3);
		LocalDateTime finalResultScheduledAt = recruitEndAt.plusDays(10);

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			new PostingDraftInput("발표 예정일 테스트", "본문", ArgumentValue.ofNullable("2026-2"),
				ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
				null, null, LocalDateTime.now(), recruitEndAt, null,
				null, null,
				null, null, null, null, null, null, null,
				null, null, null, docResultScheduledAt, finalResultScheduledAt));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "포트폴리오", null, true, null,
				new QuestionOptionsInput(null, null, null, 5, true, true, List.of(FileType.PDF, FileType.IMAGE)),
				0))));
		postingService.publish(operator.getId(), posting.getId());

		graphQlTester.document("""
			query($id: ID!) {
				posting(id: $id) {
					docResultScheduledAt
					finalResultScheduledAt
					questions { options { acceptFile acceptLink fileTypes } }
				}
			}
			""")
			.variable("id", posting.getId())
			.execute()
			.path("posting.docResultScheduledAt").entity(String.class).isEqualTo(formatDateTime(docResultScheduledAt))
			.path("posting.finalResultScheduledAt").entity(String.class)
			.isEqualTo(formatDateTime(finalResultScheduledAt))
			.path("posting.questions[0].options.acceptFile").entity(Boolean.class).isEqualTo(true)
			.path("posting.questions[0].options.acceptLink").entity(Boolean.class).isEqualTo(true)
			.path("posting.questions[0].options.fileTypes").entityList(String.class)
			.isEqualTo(List.of("PDF", "IMAGE"));
	}

	@Test
	@DisplayName("최종 결과 발표 예정일 없이 게시하면 COMMON_400이 아니라 POSTING_400과 fieldErrors로 응답한다")
	void publishPostingFailsWithFieldErrorsWhenFinalResultScheduledAtMissing() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);
		LocalDateTime recruitEndAt = LocalDateTime.now().plusDays(7);

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			new PostingDraftInput("발표 예정일 누락 테스트", "본문", ArgumentValue.ofNullable("2026-2"),
				ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
				null, null, LocalDateTime.now(), recruitEndAt, null,
				null, null,
				null, null, null, null, null, null, null,
				null, null, null, null, null));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));

		asUser(operator).document("""
			mutation($id: ID!) {
				publishPosting(id: $id) { id }
			}
			""")
			.variable("id", posting.getId())
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "POSTING_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.extracting("message")
					.contains("최종 결과 발표 예정일을 입력해주세요.");
			});
	}

	@Test
	@DisplayName("applicationCount은 제출된 지원서의 지원자 수만 세고, 같은 지원자의 여러 포지션 지원과 작성 중, 철회된 지원서는 뺀다")
	void applicationCountCountsDistinctSubmittedApplicantsOnly() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);
		Long schoolId = saveSchool().getId();

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("지원자 수 테스트 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0), new PositionInput(null, "프론트", 1, 1))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		List<Long> positionIds = positionRepository.findAllByPostingOrderBySortOrder(posting).stream()
			.map(Position::getId).toList();
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		// 지원자가 없으면 null이 아니라 0
		asUser(operator).document("query($id: ID!) { posting(id: $id) { applicationCount } }")
			.variable("id", posting.getId())
			.execute()
			.path("posting.applicationCount").entity(Integer.class).isEqualTo(0);

		// 두 포지션에 모두 지원한 지원자는 1명으로 셈
		User multiPositionApplicant = saveOperator();
		submitApplication(posting, positionIds.get(0), questionId, schoolId, multiPositionApplicant);
		submitApplication(posting, positionIds.get(1), questionId, schoolId, multiPositionApplicant);
		// 다른 지원자 1명 추가
		submitApplication(posting, positionIds.get(0), questionId, schoolId, saveOperator());
		// 작성 중(DRAFT)인 지원서는 제외
		User draftApplicant = saveOperator();
		applicationService.saveDraft(draftApplicant.getId(), posting.getId(),
			new ApplicationInput(positionIds.get(0), List.of(new AnswerInput(questionId, "답변", null)), null, null,
				null, null));
		// 탈퇴로 철회된 지원서는 제외
		Application withdrawn = submitApplication(posting, positionIds.get(0), questionId, schoolId, saveOperator());
		jdbcTemplate.update("update applications set withdrawn_at = now() where id = ?", withdrawn.getId());

		asUser(operator).document("query($id: ID!) { posting(id: $id) { applicationCount } }")
			.variable("id", posting.getId())
			.execute()
			.path("posting.applicationCount").entity(Integer.class).isEqualTo(2);
	}

	@Test
	@DisplayName("applicationCount은 그 공고 단체 운영진에게만 보이고, 그 외(다른 단체 운영진/지원자/비로그인)에는 null이다")
	void applicationCountVisibleToOperatorOnly() {
		User operator = saveOperator();
		Organization organization = saveOrganization(operator);
		Long schoolId = saveSchool().getId();
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("권한 테스트 공고"));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long positionId = positionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		Application applicant = submitApplication(posting, positionId, questionId, schoolId, saveOperator());

		String query = "query($id: ID!) { posting(id: $id) { applicationCount } }";

		asUser(operator).document(query)
			.variable("id", posting.getId())
			.execute()
			.path("posting.applicationCount").entity(Integer.class).isEqualTo(1);

		User otherOrganizationOperator = saveOperator();
		saveOrganization(otherOrganizationOperator);
		asUser(otherOrganizationOperator).document(query)
			.variable("id", posting.getId())
			.execute()
			.path("posting.applicationCount").valueIsNull();

		asUser(userRepository.findById(applicant.getUser().getId()).orElseThrow()).document(query)
			.variable("id", posting.getId())
			.execute()
			.path("posting.applicationCount").valueIsNull();

		graphQlTester.document(query)
			.variable("id", posting.getId())
			.execute()
			.path("posting.applicationCount").valueIsNull();
	}

	// 학교 인증(school_id)을 마친 뒤 지원서를 작성해 바로 제출. 각 호출마다 새 회원을 지원자로 씀
	private Application submitApplication(Posting posting, Long positionId, Long questionId, Long schoolId,
		User applicant) {
		jdbcTemplate.update("update users set school_id = ? where id = ?", schoolId, applicant.getId());
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(positionId, List.of(new AnswerInput(questionId, "답변", null)), null, null, null,
				null));
		return applicationService.submit(applicant.getId(), application.getId());
	}

	private School saveSchool() {
		return schoolRepository.save(
			School.create("지원자 수 테스트대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
	}

	private String formatDateTime(LocalDateTime value) {
		return value.atZone(LocalDateTimeScalar.ZONE).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
	}

	private PostingDraftInput basicInput(String title) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"),
			ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
			null, null, LocalDateTime.now(), LocalDateTime.now().plusDays(7), null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, LocalDateTime.now().plusDays(10), LocalDateTime.now().plusDays(14));
	}

	private PostingDraftInput withPositions(List<PositionInput> positions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			false, positions,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

	private PostingDraftInput withQuestions(List<QuestionInput> questions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			true, questions, null, null, null);
	}

	private PostingDraftInput withInterview(Boolean hasInterview,
		Integer interviewMinutes, Integer breakMinutes, AssignRule assignRule, Integer maxApplicantsPerInterview,
		Integer maxParallelInterviews, List<InterviewTimeRangeInput> interviewTimeRanges) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			hasInterview, interviewMinutes, breakMinutes, assignRule, maxApplicantsPerInterview,
			maxParallelInterviews, interviewTimeRanges,
			null, null, null, null, null);
	}

}
