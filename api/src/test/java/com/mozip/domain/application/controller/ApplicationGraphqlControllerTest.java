package com.mozip.domain.application.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.dto.AnswerInput;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.dto.AttachmentInput;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.AttachmentType;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewApplicant;
import com.mozip.domain.interview.repository.InterviewApplicantRepository;
import com.mozip.domain.interview.repository.InterviewRepository;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.dto.QuestionOptionsInput;
import com.mozip.domain.posting.entity.FileType;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.Grade;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 못 보는 두 가지: 인증 미들웨어가 로그인 안 한 요청을 막는지, docResult가 공고 상태에 따라 실제로 가려지는지
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class ApplicationGraphqlControllerTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private PostingService postingService;

	@Autowired
	private ApplicationService applicationService;

	@Autowired
	private QuestionRepository questionRepository;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private InterviewRepository interviewRepository;

	@Autowired
	private InterviewApplicantRepository interviewApplicantRepository;

	@MockitoBean
	private FileService fileService;

	@Test
	@DisplayName("로그인 없이 saveApplicationDraft를 부르면 COMMON_401이다")
	void saveApplicationDraftRequiresLogin() {
		graphQlTester.document("""
			mutation($postingId: ID!, $input: ApplicationInput!) {
				saveApplicationDraft(postingId: $postingId, input: $input) { id }
			}
			""")
			.variable("postingId", "1")
			.variable("input", Map.of())
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("docResult는 공고가 DOC_REVIEW일 때 DB 값이 PASS여도 PENDING으로 나오고, DOC_RESULT_NOTICE로 넘어가면 PASS로 나온다")
	void docResultHiddenUntilNotice() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		School school = schoolRepository.save(School.create("결과 테스트대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
		jdbcTemplate.update("update users set school_id = ? where id = ?", school.getId(), applicant.getId());
		Organization organization = organizationRepository.save(
			Organization.create("결과 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("결과 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null, null, null, null));
		applicationService.submit(applicant.getId(), application.getId());
		jdbcTemplate.update("update applications set doc_result = 'PASS' where id = ?", application.getId());
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_REVIEW);

		HttpGraphQlTester asApplicant = asUser(applicant);
		String query = """
			query($id: ID!) { application(id: $id) { docResult } }
			""";
		asApplicant.document(query)
			.variable("id", application.getId())
			.execute()
			.path("application.docResult").entity(String.class).isEqualTo("PENDING");

		// 서류 결과를 확정해야 DOC_RESULT_NOTICE로 넘어감. 확정 흐름 자체는 평가 테스트에서 봄
		jdbcTemplate.update("update postings set doc_result_confirmed_at = now() where id = ?", posting.getId());
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_RESULT_NOTICE);

		asApplicant.document(query)
			.variable("id", application.getId())
			.execute()
			.path("application.docResult").entity(String.class).isEqualTo("PASS");
	}

	@Test
	@DisplayName("첨부 url이 500자를 넘으면 COMMON_400을 던진다 (DB 길이 제약에 걸려 COMMON_500이 되면 안 됨)")
	void rejectsOversizedAttachmentUrl() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		Organization organization = organizationRepository.save(
			Organization.create("검증 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("검증 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "첨부", null, false, null,
				new QuestionOptionsInput(null, null, null, 5, true, true, List.of(FileType.PDF)), 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		String tooLongUrl = "https://" + "a".repeat(500);

		asUser(applicant).document("""
			mutation($postingId: ID!, $input: ApplicationInput!) {
				saveApplicationDraft(postingId: $postingId, input: $input) { id }
			}
			""")
			.variable("postingId", posting.getId())
			.variable("input", Map.of(
				"answers", List.of(Map.of(
					"questionId", questionId,
					"attachments", List.of(Map.of("type", "LINK", "url", tooLongUrl))))))
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400"));
	}

	@Test
	@DisplayName("Attachment.fileKey는 FILE이면 저장된 fileKey, LINK면 null이다")
	void attachmentFileKeyReflectsType() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		Organization organization = organizationRepository.save(
			Organization.create("첨부 fileKey 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("첨부 fileKey 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "첨부", null, false, null,
				new QuestionOptionsInput(null, null, null, 5, true, true, List.of(FileType.PDF)), 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		String fileKey = "application-attachment/2026/02/uuid.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(1024L);
		when(fileService.presignGet(fileKey)).thenReturn("https://presigned.example/" + fileKey);
		List<AttachmentInput> attachments = List.of(
			new AttachmentInput(AttachmentType.FILE, fileKey, "결과.pdf"),
			new AttachmentInput(AttachmentType.LINK, "https://a.com", null));
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, null, attachments)), null, null, null, null));

		asUser(applicant).document("""
			query($id: ID!) {
				application(id: $id) { answers { attachments { type fileKey } } }
			}
			""")
			.variable("id", application.getId())
			.execute()
			.path("application.answers[0].attachments[0].type").entity(String.class).isEqualTo("FILE")
			.path("application.answers[0].attachments[0].fileKey").entity(String.class).isEqualTo(fileKey)
			.path("application.answers[0].attachments[1].type").entity(String.class).isEqualTo("LINK")
			.path("application.answers[0].attachments[1].fileKey").valueIsNull();
	}

	@Test
	@DisplayName("문항이 acceptLink가 아닌데 LINK 첨부로 saveApplicationDraft를 부르면 COMMON_400(ATTACHMENT_TYPE_NOT_ALLOWED)이다")
	void saveApplicationDraftRejectsDisallowedAttachmentType() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		Organization organization = organizationRepository.save(
			Organization.create("첨부 형식 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("첨부 형식 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "첨부", null, false, null,
				new QuestionOptionsInput(null, null, null, 5, true, false, List.of(FileType.PDF)), 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		asUser(applicant).document("""
			mutation($postingId: ID!, $input: ApplicationInput!) {
				saveApplicationDraft(postingId: $postingId, input: $input) { id }
			}
			""")
			.variable("postingId", posting.getId())
			.variable("input", Map.of(
				"answers", List.of(Map.of(
					"questionId", questionId,
					"attachments", List.of(Map.of("type", "LINK", "url", "https://a.com"))))))
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_400");
				assertThat(errors.getFirst().getExtensions()).containsEntry("reason", "ATTACHMENT_TYPE_NOT_ALLOWED");
			});
	}

	@Test
	@DisplayName("제출된 지원서의 profileSnapshot에 email(contactEmail)이 담긴다")
	void applicationProfileSnapshotIncludesEmail() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		applicant.updateProfile(applicant.getName(), applicant.getProfileImageUrl(), applicant.getDepartment(),
			applicant.getGrade(), "applicant@test.com");
		userRepository.save(applicant);
		School school = schoolRepository.save(
			School.create("프로필 메일 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
		jdbcTemplate.update("update users set school_id = ? where id = ?", school.getId(), applicant.getId());
		Organization organization = organizationRepository.save(
			Organization.create("프로필 메일 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("프로필 메일 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null, null, null, null));
		applicationService.submit(applicant.getId(), application.getId());

		asUser(applicant).document("""
			query($id: ID!) { application(id: $id) { profileSnapshot } }
			""")
			.variable("id", application.getId())
			.execute()
			.path("application.profileSnapshot.email").entity(String.class).isEqualTo("applicant@test.com");
	}

	@Test
	@DisplayName("지원서의 department, grade, profileImageUrl, profileImageFileKey가 저장한 그대로 조회된다")
	void applicationExposesDepartmentGradeAndProfileImageFields() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		Organization organization = organizationRepository.save(
			Organization.create("프로필 필드 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("프로필 필드 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		String fileKey = "profile-image/2026/02/uuid.png";
		when(fileService.presignPublicGet(fileKey)).thenReturn("https://presigned.example/" + fileKey);
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null,
				"컴퓨터공학과", Grade.SECOND, fileKey));

		asUser(applicant).document("""
			query($id: ID!) {
				application(id: $id) { department grade profileImageUrl profileImageFileKey }
			}
			""")
			.variable("id", application.getId())
			.execute()
			.path("application.department").entity(String.class).isEqualTo("컴퓨터공학과")
			.path("application.grade").entity(String.class).isEqualTo("SECOND")
			.path("application.profileImageUrl").entity(String.class).isEqualTo("https://presigned.example/" + fileKey)
			.path("application.profileImageFileKey").entity(String.class).isEqualTo(fileKey);
	}

	@Test
	@DisplayName("공고가 profilePhotoRequired인데 프로필 사진 없이 제출하면 APPLICATION_400(fieldErrors profileImage)이다")
	void submitApplicationRejectsMissingRequiredProfilePhoto() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		School school = schoolRepository.save(
			School.create("필수 사진 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
		jdbcTemplate.update("update users set school_id = ? where id = ?", school.getId(), applicant.getId());
		Organization organization = organizationRepository.save(
			Organization.create("필수 사진 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("필수 사진 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withProfilePhotoRequired(true));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null, null, null, null));

		asUser(applicant).document("""
			mutation($id: ID!) { submitApplication(id: $id) { id } }
			""")
			.variable("id", application.getId())
			.execute()
			.errors()
			.satisfy(errors -> {
				assertThat(errors.getFirst().getExtensions()).containsEntry("code", "APPLICATION_400");
				assertThat(errors.getFirst().getExtensions().get("fieldErrors"))
					.asInstanceOf(InstanceOfAssertFactories.LIST)
					.anySatisfy(fe -> assertThat(fe).hasFieldOrPropertyWithValue("field", "profileImage"));
			});
	}

	@Test
	@DisplayName("로그인 없이 myApplications를 부르면 COMMON_401이다")
	void myApplicationsRequiresLogin() {
		graphQlTester.document("{ myApplications { tabCounts { writing inProgress ended } } }")
			.execute()
			.errors()
			.satisfy(errors -> assertThat(errors.getFirst().getExtensions()).containsEntry("code", "COMMON_401"));
	}

	@Test
	@DisplayName("myApplications는 작성 중/진행 중/종료 탭으로 나누고 tabCounts를 돌려주며, 철회된 지원서는 뺀다")
	void myApplicationsGroupsIntoTabsAndExcludesWithdrawn() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		Organization organization = organizationRepository.save(
			Organization.create("탭 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting inProgressPosting = publishedPosting(operator, organization, "진행 중 공고 " + System.nanoTime());
		Application inProgressApplication = submitApplication(applicant, inProgressPosting);

		Posting endedPosting = publishedPosting(operator, organization, "종료 공고 " + System.nanoTime());
		Application endedApplication = submitApplication(applicant, endedPosting);
		jdbcTemplate.update("update postings set status = 'ENDED' where id = ?", endedPosting.getId());

		Posting writingPosting = publishedPosting(operator, organization, "작성 중 공고 " + System.nanoTime());
		Application writingApplication = applicationService.saveDraft(applicant.getId(), writingPosting.getId(),
			new ApplicationInput(null, List.of(), null, null, null, null));

		Posting withdrawnPosting = publishedPosting(operator, organization, "철회 공고 " + System.nanoTime());
		Application withdrawnApplication = submitApplication(applicant, withdrawnPosting);
		jdbcTemplate.update("update applications set withdrawn_at = now() where id = ?", withdrawnApplication.getId());

		HttpGraphQlTester asApplicant = asUser(applicant);
		String query = """
			query($tab: MyApplicationTab) {
				myApplications(tab: $tab) {
					tabCounts { writing inProgress ended }
					applications { id }
				}
			}
			""";

		var allTabsResponse = asApplicant.document(query)
			.variable("tab", null)
			.execute();
		allTabsResponse.path("myApplications.tabCounts.writing").entity(Integer.class).isEqualTo(1);
		allTabsResponse.path("myApplications.tabCounts.inProgress").entity(Integer.class).isEqualTo(1);
		allTabsResponse.path("myApplications.tabCounts.ended").entity(Integer.class).isEqualTo(1);
		List<String> allIds = allTabsResponse.path("myApplications.applications[*].id")
			.entityList(String.class).get();
		assertThat(allIds).containsExactlyInAnyOrder(inProgressApplication.getId().toString(),
			endedApplication.getId().toString(), writingApplication.getId().toString());

		var endedTabResponse = asApplicant.document(query)
			.variable("tab", "ENDED")
			.execute();
		endedTabResponse.path("myApplications.tabCounts.ended").entity(Integer.class).isEqualTo(1);
		endedTabResponse.path("myApplications.applications[*].id").entityList(String.class)
			.containsExactly(endedApplication.getId().toString());
	}

	@Test
	@DisplayName("Application.interview은 그 공고 단체 운영진에게는 배정돼 있으면 항상 보이고, 지원자 본인에게는 발표 후·합격·타임테이블 확정 후에만 보인다")
	void applicationInterviewVisibility() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		Organization organization = organizationRepository.save(
			Organization.create("면접 정보 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
		Posting posting = publishedPosting(operator, organization, "면접 정보 공고 " + System.nanoTime());
		Application application = submitApplication(applicant, posting);
		User unassignedApplicant = saveUser("미배정 지원자");
		Application unassignedApplication = submitApplication(unassignedApplicant, posting);
		User failedApplicant = saveUser("불합격 지원자");
		Application failedApplication = submitApplication(failedApplicant, posting);

		LocalDateTime startAt = LocalDateTime.of(2026, 10, 21, 13, 0);
		Interview interview = interviewRepository.save(Interview.create(posting, startAt, startAt.plusMinutes(20), 1));
		interview.changeLocation("401호");
		interviewRepository.save(interview);
		interviewApplicantRepository.save(InterviewApplicant.create(interview, application));

		String query = "query($id: ID!) { application(id: $id) { interview { startAt endAt location } } }";

		// 운영진은 발표 전/확정 전이어도 배정돼 있으면 항상 봄
		asUser(operator).document(query)
			.variable("id", application.getId())
			.execute()
			.errors().verify()
			.path("application.interview.location").entity(String.class).isEqualTo("401호");

		// 지원자 본인은 발표 전이라 아직 안 보임
		asUser(applicant).document(query)
			.variable("id", application.getId())
			.execute()
			.path("application.interview").valueIsNull();

		jdbcTemplate.update("update applications set doc_result = 'PASS' where id in (?, ?)", application.getId(),
			unassignedApplication.getId());
		jdbcTemplate.update("update applications set doc_result = 'FAIL' where id = ?", failedApplication.getId());
		jdbcTemplate.update(
			"update postings set status = 'DOC_RESULT_NOTICE', timetable_confirmed_at = now() where id = ?",
			posting.getId());

		asUser(applicant).document(query)
			.variable("id", application.getId())
			.execute()
			.path("application.interview.location").entity(String.class).isEqualTo("401호")
			.path("application.interview.startAt").entity(String.class).satisfies(
				value -> assertThat(value).isNotBlank());

		// 발표 후·합격·확정이어도 면접 칸에 배정되지 않았으면 안 보임
		asUser(unassignedApplicant).document(query)
			.variable("id", unassignedApplication.getId())
			.execute()
			.path("application.interview").valueIsNull();

		// 서류 불합격이면 발표 후·확정이어도 안 보임
		asUser(failedApplicant).document(query)
			.variable("id", failedApplication.getId())
			.execute()
			.path("application.interview").valueIsNull();
	}

	@Test
	@DisplayName("ZIP 첨부를 허용한 문항에 올리면 저장/제출이 통과하고, 다운로드 url은 원래 파일명으로 presignGet을 호출한다")
	void zipAttachmentIsAllowedAndDownloadsWithOriginalFileName() {
		User operator = saveUser("운영진");
		User applicant = saveUser("지원자");
		School school = schoolRepository.save(
			School.create("ZIP 첨부 대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
		jdbcTemplate.update("update users set school_id = ? where id = ?", school.getId(), applicant.getId());
		Organization organization = organizationRepository.save(
			Organization.create("ZIP 첨부 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("ZIP 첨부 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.FILE_LINK, "첨부", null, false, null,
				new QuestionOptionsInput(null, null, null, 5, true, false, List.of(FileType.ZIP)), 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		String fileKey = "application-attachment/2026/02/uuid.zip";
		when(fileService.headObjectSize(fileKey)).thenReturn(1024L);
		when(fileService.presignGet(fileKey, "포트폴리오.zip")).thenReturn("https://presigned.example/named.zip");
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null,
				List.of(new AnswerInput(questionId, null,
					List.of(new AttachmentInput(AttachmentType.FILE, fileKey, "포트폴리오.zip")))),
				null, null, null, null));
		applicationService.submit(applicant.getId(), application.getId());

		asUser(applicant).document("""
			query($id: ID!) {
				application(id: $id) { status answers { attachments { url fileName } } }
			}
			""")
			.variable("id", application.getId())
			.execute()
			.path("application.status").entity(String.class).isEqualTo("SUBMITTED")
			.path("application.answers[0].attachments[0].url").entity(String.class)
			.isEqualTo("https://presigned.example/named.zip")
			.path("application.answers[0].attachments[0].fileName").entity(String.class).isEqualTo("포트폴리오.zip");
	}

	private Posting publishedPosting(User operator, Organization organization, String title) {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput(title));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		return posting;
	}

	// submit은 학교 인증을 요구해서, 아직 인증되지 않은 지원자는 여기서 바로 인증시킴
	private Application submitApplication(User applicant, Posting posting) {
		School school = schoolRepository.save(
			School.create("지원 테스트대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
		jdbcTemplate.update("update users set school_id = ? where id = ?", school.getId(), applicant.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null, null, null, null));
		return applicationService.submit(applicant.getId(), application.getId());
	}

	private PostingDraftInput basicInput(String title) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"),
			ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
			null, null, LocalDateTime.now(), LocalDateTime.now().plusDays(7), null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, LocalDateTime.now().plusDays(10), LocalDateTime.now().plusDays(14));
	}

	private PostingDraftInput withProfilePhotoRequired(boolean profilePhotoRequired) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, profilePhotoRequired, null, null);
	}

	private PostingDraftInput withNoPosition() {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			true, List.of(),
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

	private User saveUser(String name) {
		String phone = "0109" + String.format("%07d", ThreadLocalRandom.current().nextInt(10_000_000));
		return userRepository.save(User.create(phone, "encoded", name, false, LocalDateTime.now()));
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
