package com.mozip.domain.organization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.OrganizationTestFixtures;
import com.mozip.domain.organization.dto.CreateOrganizationInput;
import com.mozip.domain.organization.dto.ResubmitOrganizationInput;
import com.mozip.domain.organization.dto.UpdateOrganizationInput;
import com.mozip.domain.organization.entity.CouncilLevel;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationField;
import com.mozip.domain.organization.entity.OrganizationFieldTag;
import com.mozip.domain.organization.entity.OrganizationKeyword;
import com.mozip.domain.organization.entity.OrganizationLink;
import com.mozip.domain.organization.entity.OrganizationLinkType;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.exception.OrganizationConflictReason;
import com.mozip.domain.organization.exception.OrganizationErrorCode;
import com.mozip.domain.organization.exception.OrganizationInputReason;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationEmailVerificationCodeRepository;
import com.mozip.domain.organization.repository.OrganizationFieldTagRepository;
import com.mozip.domain.organization.repository.OrganizationKeywordRepository;
import com.mozip.domain.organization.repository.OrganizationLinkRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
@RecordApplicationEvents
class OrganizationServiceTest {

	@Autowired
	private OrganizationService organizationService;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private SchoolRepository schoolRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private OrganizationKeywordRepository keywordRepository;

	@Autowired
	private OrganizationFieldTagRepository fieldTagRepository;

	@Autowired
	private OrganizationLinkRepository linkRepository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private OrganizationEmailVerificationCodeRepository emailCodeRepository;

	@Autowired
	private ApplicationEvents events;

	@MockitoBean
	private FileService fileService;

	private User user;
	private User other;
	private School school;

	@BeforeEach
	void setUp() {
		user = userRepository.save(User.create("01099990011", "encoded", "대표자", false, LocalDateTime.now()));
		other = userRepository.save(User.create("01099990012", "encoded", "다른 회원", false, LocalDateTime.now()));
		school = schoolRepository.save(School.create("테스트대학교", "test.ac.kr"));
	}

	@Test
	@DisplayName("단체를 만들면 PENDING 상태로 저장되고 호출자가 대표자로 등록된다")
	void createOrganization() {
		String name = OrganizationTestFixtures.randomName();
		String email = OrganizationTestFixtures.randomEmail();
		Organization organization = create(user, new CreateOrganizationInput("  " + name + " ",
			OrganizationType.STUDENT_COUNCIL, CouncilLevel.UNIVERSITY, OrganizationScope.CAMPUS, school.getId(), true,
			"https://example.com/proof", null, email));

		assertThat(organization.getId()).isNotNull();
		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
		assertThat(organization.getCouncilLevel()).isEqualTo(CouncilLevel.UNIVERSITY);
		assertThat(organization.getSchool().getId()).isEqualTo(school.getId());
		assertThat(organization.isNoTeam()).isTrue();
		assertThat(organization.getProofLink()).isEqualTo("https://example.com/proof");
		assertThat(organization.getName()).isEqualTo(name);
		assertThat(organization.getEmail()).isEqualTo(email);

		List<Member> memberships = memberRepository.findAllByUserIdAndLeftAtIsNull(user.getId());
		assertThat(memberships).hasSize(1);
		assertThat(memberships.getFirst().getRole()).isEqualTo(MemberRole.REPRESENTATIVE);
		assertThat(memberships.getFirst().getOrganization().getId()).isEqualTo(organization.getId());
	}

	@Test
	@DisplayName("증빙 파일 fileKey로 등록하면 저장된다")
	void createsOrganizationWithProofFileKey() {
		String fileKey = "org-proof/2026/02/proof.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(102400L);

		Organization organization = create(user, new CreateOrganizationInput(OrganizationTestFixtures.randomName(),
			OrganizationType.CLUB, null, OrganizationScope.UNION, null, false, null, fileKey,
			OrganizationTestFixtures.randomEmail()));

		assertThat(organization.getProofFileKey()).isEqualTo(fileKey);
	}

	@Test
	@DisplayName("다른 purpose로 발급받은 fileKey로 등록하면 COMMON_400을 던진다")
	void rejectsProofFileKeyWithWrongPrefix() {
		assertInvalidProofFileKey("application-attachment/2026/02/a.pdf");
	}

	@Test
	@DisplayName("업로드가 끝나지 않아 S3에 없는 fileKey로 등록하면 COMMON_400을 던진다")
	void rejectsProofFileKeyNotUploaded() {
		String fileKey = "org-proof/2026/02/missing.pdf";
		when(fileService.headObjectSize(fileKey)).thenThrow(NoSuchKeyException.builder().build());

		assertInvalidProofFileKey(fileKey);
	}

	@Test
	@DisplayName("재등록할 때도 fileKey를 검증하고 저장한다")
	void resubmitValidatesAndSavesProofFileKey() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());
		organization.reject("사유");
		String fileKey = "org-proof/2026/02/resubmit.pdf";
		when(fileService.headObjectSize(fileKey)).thenReturn(1024L);

		Organization result = organizationService.resubmitOrganization(user.getId(), organization.getId(),
			new ResubmitOrganizationInput(organization.getName(), OrganizationType.CLUB, null,
				OrganizationScope.UNION, null, null, fileKey, organization.getEmail()));

		assertThat(result.getProofFileKey()).isEqualTo(fileKey);
	}

	private void assertInvalidProofFileKey(String fileKey) {
		assertThatThrownBy(() -> create(user, new CreateOrganizationInput(OrganizationTestFixtures.randomName(),
			OrganizationType.CLUB, null, OrganizationScope.UNION, null, false, null, fileKey,
			OrganizationTestFixtures.randomEmail())))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT));
	}

	@Test
	@DisplayName("학생회는 세부 구분 없이도 만들 수 있다")
	void councilLevelOptional() {
		Organization council = create(user, OrganizationTestFixtures.input(OrganizationTestFixtures.randomName(),
			OrganizationType.STUDENT_COUNCIL, null, OrganizationScope.CAMPUS, school.getId(), false));

		assertThat(council.getCouncilLevel()).isNull();
	}

	@Test
	@DisplayName("학생회가 아닌데 세부 구분이 있으면 COMMON_400 COUNCIL_LEVEL_NOT_ALLOWED다")
	void councilLevelNotAllowed() {
		assertInvalid(OrganizationTestFixtures.input("동아리", OrganizationType.CLUB, CouncilLevel.COLLEGE,
			OrganizationScope.CAMPUS, school.getId(), false), OrganizationInputReason.COUNCIL_LEVEL_NOT_ALLOWED);
	}

	@Test
	@DisplayName("연합인데 학교가 있으면 SCHOOL_NOT_ALLOWED, 교내인데 학교가 없으면 SCHOOL_REQUIRED다")
	void schoolRules() {
		assertInvalid(OrganizationTestFixtures.input("연합", OrganizationType.CLUB, null, OrganizationScope.UNION,
			school.getId(), false), OrganizationInputReason.SCHOOL_NOT_ALLOWED);
		assertInvalid(OrganizationTestFixtures.input("교내", OrganizationType.CLUB, null, OrganizationScope.CAMPUS,
			null, false), OrganizationInputReason.SCHOOL_REQUIRED);
	}

	@Test
	@DisplayName("없는 학교 id면 COMMON_400 SCHOOL_NOT_FOUND다")
	void schoolNotFound() {
		assertThatThrownBy(() -> create(user, OrganizationTestFixtures.input(OrganizationTestFixtures.randomName(),
			OrganizationType.CLUB, null, OrganizationScope.CAMPUS, Long.MAX_VALUE, false)))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT);
				assertThat(e.getReason()).isEqualTo(OrganizationInputReason.SCHOOL_NOT_FOUND.name());
				assertThat(e.getContext()).containsEntry("schoolId", Long.MAX_VALUE);
			});
	}

	@Test
	@DisplayName("앞뒤 공백과 대소문자만 다른 이름은 쓸 수 없고 ORG_409 NAME_DUPLICATED다")
	void nameDuplicated() {
		String name = "Mozip " + OrganizationTestFixtures.randomName();
		create(user, OrganizationTestFixtures.input(name, OrganizationType.CLUB, null, OrganizationScope.UNION, null,
			false));

		assertThat(organizationService.isNameAvailable(" " + name.toUpperCase() + " ")).isFalse();
		assertThatThrownBy(() -> create(other, OrganizationTestFixtures.input(name.toLowerCase(),
			OrganizationType.CLUB, null, OrganizationScope.UNION, null, false)))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.CONFLICT);
				assertThat(e.getReason()).isEqualTo(OrganizationConflictReason.NAME_DUPLICATED.name());
			});
	}

	@Test
	@DisplayName("미승인된 단체의 이름과 메일은 다른 단체가 다시 쓸 수 있다")
	void rejectedNameAndEmailReusable() {
		Organization rejected = create(user, OrganizationTestFixtures.unionClub());
		rejected.reject("증빙 자료가 확인되지 않습니다.");

		Organization reused = create(other, new CreateOrganizationInput(rejected.getName(), OrganizationType.CLUB,
			null, OrganizationScope.UNION, null, false, null, null, rejected.getEmail()));

		assertThat(reused.getName()).isEqualTo(rejected.getName());
		assertThat(organizationService.isNameAvailable(rejected.getName())).isFalse();
	}

	@Test
	@DisplayName("비었거나 50자를 넘는 이름은 쓸 수 없다고 돌려준다")
	void nameAvailableInvalid() {
		assertThat(organizationService.isNameAvailable("  ")).isFalse();
		assertThat(organizationService.isNameAvailable(null)).isFalse();
		assertThat(organizationService.isNameAvailable("가".repeat(51))).isFalse();
		assertThat(organizationService.isNameAvailable(OrganizationTestFixtures.randomName())).isTrue();
	}

	@Test
	@DisplayName("다른 단체가 쓰는 메일이면 ORG_409 EMAIL_ALREADY_USED, 인증하지 않은 메일이면 COMMON_400 EMAIL_NOT_VERIFIED다")
	void emailRules() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		assertThatThrownBy(() -> create(other, new CreateOrganizationInput(OrganizationTestFixtures.randomName(),
			OrganizationType.CLUB, null, OrganizationScope.UNION, null, false, null, null,
			organization.getEmail().toUpperCase())))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.CONFLICT);
				assertThat(e.getReason()).isEqualTo(OrganizationConflictReason.EMAIL_ALREADY_USED.name());
			});
		assertThatThrownBy(() -> organizationService.createOrganization(user.getId(),
			OrganizationTestFixtures.unionClub()))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT);
				assertThat(e.getReason()).isEqualTo(OrganizationInputReason.EMAIL_NOT_VERIFIED.name());
			});
	}

	@Test
	@DisplayName("미승인된 단체를 대표자가 다시 등록하면 PENDING이 되고 이전 사유와 함께 심사 요청이 나간다")
	void resubmitOrganization() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());
		organization.reject("증빙 자료가 확인되지 않습니다.");
		events.clear();
		String newName = OrganizationTestFixtures.randomName();

		Organization result = organizationService.resubmitOrganization(user.getId(), organization.getId(),
			new ResubmitOrganizationInput(newName, OrganizationType.CLUB, null, OrganizationScope.CAMPUS,
				school.getId(), "https://example.com/proof", null, organization.getEmail()));

		assertThat(result.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
		assertThat(result.getRejectReason()).isNull();
		assertThat(result.getName()).isEqualTo(newName);
		assertThat(result.getSchool().getId()).isEqualTo(school.getId());
		assertThat(events.stream(OrganizationReviewRequestedEvent.class))
			.singleElement()
			.satisfies(event -> {
				assertThat(event.isResubmission()).isTrue();
				assertThat(event.previousRejectReason()).isEqualTo("증빙 자료가 확인되지 않습니다.");
			});
	}

	@Test
	@DisplayName("다시 등록할 때 메일을 바꾸면 새 메일은 인증을 마쳐야 한다")
	void resubmitWithNewEmail() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());
		organization.reject("사유");
		String newEmail = OrganizationTestFixtures.randomEmail();
		ResubmitOrganizationInput input = new ResubmitOrganizationInput(organization.getName(), OrganizationType.CLUB,
			null, OrganizationScope.UNION, null, null, null, newEmail);

		assertThatThrownBy(() -> organizationService.resubmitOrganization(user.getId(), organization.getId(), input))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getReason()).isEqualTo(OrganizationInputReason.EMAIL_NOT_VERIFIED.name()));

		emailCodeRepository.markConfirmed(newEmail);
		organizationService.resubmitOrganization(user.getId(), organization.getId(), input);

		assertThat(organization.getEmail()).isEqualTo(newEmail);
		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
	}

	@Test
	@DisplayName("미승인 상태가 아니면 ORG_409 NOT_REJECTED, 대표자가 아니면 COMMON_403이다")
	void resubmitRules() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());
		ResubmitOrganizationInput input = new ResubmitOrganizationInput(organization.getName(), OrganizationType.CLUB,
			null, OrganizationScope.UNION, null, null, null, organization.getEmail());

		assertThatThrownBy(() -> organizationService.resubmitOrganization(user.getId(), organization.getId(), input))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.CONFLICT);
				assertThat(e.getReason()).isEqualTo(OrganizationConflictReason.NOT_REJECTED.name());
			});

		organization.reject("사유");
		assertThatThrownBy(() -> organizationService.resubmitOrganization(other.getId(), organization.getId(), input))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));
	}

	@Test
	@DisplayName("승인된 단체의 운영진이 개설 안내를 확인하면 처음 본 시각이 남고 다시 불러도 바뀌지 않는다")
	void markApprovalNoticeSeen() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		assertThatThrownBy(() -> organizationService.markApprovalNoticeSeen(user.getId(), organization.getId()))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.CONFLICT);
				assertThat(e.getReason()).isEqualTo(OrganizationConflictReason.NOT_APPROVED.name());
			});

		organization.approve();
		assertThatThrownBy(() -> organizationService.markApprovalNoticeSeen(other.getId(), organization.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));

		LocalDateTime first = organizationService.markApprovalNoticeSeen(user.getId(), organization.getId())
			.getApprovalNoticeSeenAt();
		LocalDateTime second = organizationService.markApprovalNoticeSeen(user.getId(), organization.getId())
			.getApprovalNoticeSeenAt();

		assertThat(first).isNotNull();
		assertThat(second).isEqualTo(first);
	}

	@Test
	@DisplayName("없는 단체를 조회하면 ORG_404다")
	void getOrganizationNotFound() {
		assertThatThrownBy(() -> organizationService.getOrganization(Long.MAX_VALUE))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.ORGANIZATION_NOT_FOUND));
	}

	@Test
	@DisplayName("DB의 부분 unique index가 단체당 대표자 2명을 막는다")
	void representativeUniqueIndex() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		assertThatThrownBy(() -> memberRepository.saveAndFlush(
			Member.create(organization, other, null, MemberRole.REPRESENTATIVE)))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	@DisplayName("프로필을 수정하면 컬럼이 바뀌고 키워드/분야/링크는 보낸 목록으로 전체 교체된다")
	void updateOrganization() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		organizationService.updateOrganization(user.getId(), organization.getId(), profileInput(
			List.of(OrganizationField.IT_DEV, OrganizationField.DESIGN_MEDIA, OrganizationField.IT_DEV),
			List.of(" 개발 ", "개발", "디자인"),
			List.of("instagram.com/mozip", "https://www.youtube.com/@mozip", "https://mozip.kr")));

		assertThat(organization.getTagline()).isEqualTo("한 줄 소개");
		assertThat(organization.getEmail()).isEqualTo("club@example.com");
		assertThat(fieldTagRepository.findAllByOrganizationInOrderById(List.of(organization)))
			.extracting(OrganizationFieldTag::getField)
			.containsExactly(OrganizationField.IT_DEV, OrganizationField.DESIGN_MEDIA);
		assertThat(keywordRepository.findAllByOrganizationInOrderById(List.of(organization)))
			.extracting(OrganizationKeyword::getKeyword)
			.containsExactly("개발", "디자인");
		assertThat(linkRepository.findAllByOrganizationInOrderById(List.of(organization)))
			.extracting(OrganizationLink::getType, OrganizationLink::getUrl)
			.containsExactly(
				tuple(OrganizationLinkType.INSTAGRAM, "https://instagram.com/mozip"),
				tuple(OrganizationLinkType.YOUTUBE, "https://www.youtube.com/@mozip"),
				tuple(OrganizationLinkType.WEBSITE, "https://mozip.kr"));

		// 같은 키워드를 유지한 채 다시 저장해도 unique index에 걸리지 않고, 빠진 항목은 지워진다
		organizationService.updateOrganization(user.getId(), organization.getId(), profileInput(
			List.of(OrganizationField.SPORTS), List.of("개발"), List.of("https://mozip.kr")));
		keywordRepository.flush();

		assertThat(keywordRepository.findAllByOrganizationInOrderById(List.of(organization)))
			.extracting(OrganizationKeyword::getKeyword)
			.containsExactly("개발");
		assertThat(fieldTagRepository.findAllByOrganizationInOrderById(List.of(organization)))
			.extracting(OrganizationFieldTag::getField)
			.containsExactly(OrganizationField.SPORTS);
		assertThat(linkRepository.findAllByOrganizationInOrderById(List.of(organization))).hasSize(1);
	}

	@Test
	@DisplayName("단체 운영진이 아니면 프로필을 수정할 수 없다 (COMMON_403)")
	void updateOrganizationForbidden() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		assertThatThrownBy(() -> organizationService.updateOrganization(other.getId(), organization.getId(),
			profileInput(List.of(OrganizationField.ETC), List.of("키워드"), List.of("https://mozip.kr"))))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));
	}

	@Test
	@DisplayName("학생회가 아니면 활동 분야가 1개 이상이어야 하고, 학생회는 활동 분야를 넣을 수 없다")
	void fieldsRules() {
		Organization club = create(user, OrganizationTestFixtures.unionClub());
		Organization council = create(user, OrganizationTestFixtures.input(OrganizationTestFixtures.randomName(),
			OrganizationType.STUDENT_COUNCIL, CouncilLevel.UNIVERSITY, OrganizationScope.CAMPUS, school.getId(), true));

		assertInvalidUpdate(club, profileInput(List.of(), List.of("키워드"), List.of("https://mozip.kr")),
			OrganizationInputReason.FIELDS_REQUIRED);
		assertInvalidUpdate(council,
			profileInput(List.of(OrganizationField.ETC), List.of("키워드"), List.of("https://mozip.kr")),
			OrganizationInputReason.FIELDS_NOT_ALLOWED);
	}

	@Test
	@DisplayName("호스트를 읽을 수 없거나 http, https가 아니거나 https://를 붙여 500자를 넘는 링크면 COMMON_400 LINK_URL_INVALID다")
	void linkUrlInvalid() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		for (String link : List.of("https://", "javascript://example.com/%0aalert(1)", "ftp://example.com",
			"a".repeat(490) + ".com")) {
			assertInvalidUpdate(organization,
				profileInput(List.of(OrganizationField.ETC), List.of("키워드"), List.of(link)),
				OrganizationInputReason.LINK_URL_INVALID);
		}
	}

	@Test
	@DisplayName("빈 이메일은 null로 저장한다")
	void blankEmailBecomesNull() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		organizationService.updateOrganization(user.getId(), organization.getId(), new UpdateOrganizationInput(
			"한 줄 소개", null, " ", List.of(OrganizationField.ETC), List.of("키워드"), List.of("https://mozip.kr")));

		assertThat(organization.getEmail()).isNull();
	}

	@Test
	@DisplayName("키워드 자동완성은 승인된 단체의 인기 키워드부터 반환하고 직무 후보를 보완한다")
	void keywordSuggestions() {
		Organization first = create(user, OrganizationTestFixtures.unionClub());
		Organization second = create(user, OrganizationTestFixtures.unionClub());
		Organization third = create(other, OrganizationTestFixtures.unionClub());
		organizationService.updateOrganization(user.getId(), first.getId(),
			profileInput(List.of(OrganizationField.ETC), List.of("개발", "개발자", "디자인"), List.of("https://mozip.kr")));
		organizationService.updateOrganization(user.getId(), second.getId(),
			profileInput(List.of(OrganizationField.ETC), List.of("개발자", "디자인"), List.of("https://mozip.kr")));
		organizationService.updateOrganization(other.getId(), third.getId(),
			profileInput(List.of(OrganizationField.ETC), List.of("개발팀", "웹개발"), List.of("https://mozip.kr")));
		keywordRepository.flush();
		// 심사 승인 API가 아직 없어 상태만 직접 바꿈. third는 심사 전으로 남김
		jdbcTemplate.update("update organizations set review_status = 'APPROVED' where id in (?, ?)",
			first.getId(), second.getId());

		assertThat(organizationService.getKeywordSuggestions("개")).startsWith("개발자", "개발")
			.contains("개발PM").doesNotContain("개발팀").hasSizeLessThanOrEqualTo(10);
		assertThat(organizationService.getKeywordSuggestions("개발자")).containsExactly("개발자");
		assertThat(organizationService.getKeywordSuggestions("%")).isEmpty();
		assertThat(organizationService.getKeywordSuggestions("  ")).isEmpty();
		assertThat(organizationService.getKeywordSuggestions("개".repeat(21))).isEmpty();
	}

	@Test
	@DisplayName("단체에 사용된 적 없는 직무 키워드도 자동완성 후보로 반환한다")
	void suggestsCatalogKeywordsWithoutOrganizationUsage() {
		assertThat(organizationService.getKeywordSuggestions("백엔드")).contains("백엔드/서버개발");
		assertThat(organizationService.getKeywordSuggestions("간호")).contains("간호사");
		assertThat(organizationService.getKeywordSuggestions("java")).contains("Java", "Javascript");
	}

	@Test
	@DisplayName("기존 단체 키워드를 직무 키워드보다 먼저 반환하고 대소문자만 다른 후보는 합친다")
	void keepsExistingKeywordAndDeduplicatesCatalog() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());
		organizationService.updateOrganization(user.getId(), organization.getId(),
			profileInput(List.of(OrganizationField.IT_DEV), List.of("java"), List.of("https://mozip.kr")));
		keywordRepository.flush();
		jdbcTemplate.update("update organizations set review_status = 'APPROVED' where id = ?", organization.getId());

		assertThat(organizationService.getKeywordSuggestions("ja")).startsWith("java")
			.contains("Javascript").doesNotContain("Java").doesNotHaveDuplicates();
	}

	@Test
	@DisplayName("기존 단체 키워드로 10개가 채워지면 직무 후보를 추가하지 않는다")
	void limitsCombinedSuggestions() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());
		List<String> keywords = IntStream.range(0, 10).mapToObj(i -> "개발테스트" + i).toList();
		organizationService.updateOrganization(user.getId(), organization.getId(),
			profileInput(List.of(OrganizationField.IT_DEV), keywords, List.of("https://mozip.kr")));
		keywordRepository.flush();
		jdbcTemplate.update("update organizations set review_status = 'APPROVED' where id = ?", organization.getId());

		assertThat(organizationService.getKeywordSuggestions("개발")).containsExactlyElementsOf(keywords);
	}

	@Test
	@DisplayName("ORG_LOGO 용도로 발급받지 않은 fileKey면 COMMON_400을 던진다")
	void wrongPurposeFileKey() {
		assertThatThrownBy(() -> organizationService.updateLogo(1L, "posting-image/2026/01/a.png", user.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT));
	}

	@Test
	@DisplayName("로고를 바꿀 단체가 없으면 ORG_404를 던진다")
	void updateLogoOrganizationNotFound() {
		assertThatThrownBy(
			() -> organizationService.updateLogo(Long.MAX_VALUE, "org-logo/2026/01/a.png", user.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.ORGANIZATION_NOT_FOUND));
	}

	@Test
	@DisplayName("그 단체의 운영진이 아니면 COMMON_403을 던진다")
	void notMember() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		assertThatThrownBy(
			() -> organizationService.updateLogo(organization.getId(), "org-logo/2026/01/a.png", other.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));
	}

	@Test
	@DisplayName("운영진이면 fileKey를 그대로 logoUrl 컬럼에 저장한다")
	void updatesLogo() {
		Organization organization = create(user, OrganizationTestFixtures.unionClub());

		Organization result = organizationService.updateLogo(organization.getId(), "org-logo/2026/01/a.png",
			user.getId());

		assertThat(result.getLogoUrl()).isEqualTo("org-logo/2026/01/a.png");
	}

	private static UpdateOrganizationInput profileInput(List<OrganizationField> fields, List<String> keywords,
		List<String> links) {
		return new UpdateOrganizationInput("한 줄 소개", "자세한 소개", "club@example.com", fields, keywords, links);
	}

	private void assertInvalidUpdate(Organization organization, UpdateOrganizationInput input,
		OrganizationInputReason reason) {
		assertThatThrownBy(() -> organizationService.updateOrganization(user.getId(), organization.getId(), input))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT);
				assertThat(e.getReason()).isEqualTo(reason.name());
			});
	}

	private Organization create(User owner, CreateOrganizationInput input) {
		return OrganizationTestFixtures.create(organizationService, emailCodeRepository, owner.getId(), input);
	}

	private void assertInvalid(CreateOrganizationInput input, OrganizationInputReason reason) {
		Consumer<BusinessException> check = e -> {
			assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.INVALID_INPUT);
			assertThat(e.getReason()).isEqualTo(reason.name());
		};
		assertThatThrownBy(() -> create(user, input)).isInstanceOfSatisfying(BusinessException.class, check);
	}

}
