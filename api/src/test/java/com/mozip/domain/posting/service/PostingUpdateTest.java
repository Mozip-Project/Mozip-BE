package com.mozip.domain.posting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.dto.PositionInput;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.entity.Question;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.exception.PostingConflictReason;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.config.graphql.LocalDateTimeScalar;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

// updatePosting(#156)은 서비스 자신의 @Transactional 경계로 진짜 커밋/롤백을 해야 "전체 검증 실패 시 저장 안 됨"을
// 검증할 수 있어서, 테스트 클래스에는 @Transactional을 안 붙임(SendNoticeNotifierTest와 같은 이유). 만든 행은 @AfterEach에서 지움
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class PostingUpdateTest {

	@Autowired
	private PostingService postingService;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private PositionRepository positionRepository;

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
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private PlatformTransactionManager transactionManager;

	private final List<Long> postingIds = new ArrayList<>();
	private final List<Long> userIds = new ArrayList<>();
	private User operator;
	private User other;
	private Organization organization;
	private School school;

	@BeforeEach
	void setUp() {
		operator = saveUser("운영진");
		other = saveUser("다른회원");
		organization = organizationRepository.save(
			Organization.create("수정 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
		school = schoolRepository.save(School.create("수정 테스트대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));
	}

	@AfterEach
	void cleanUp() {
		for (Long postingId : postingIds) {
			jdbcTemplate.update(
				"delete from answers where application_id in (select id from applications where posting_id = ?)",
				postingId);
			jdbcTemplate.update("delete from applications where posting_id = ?", postingId);
			jdbcTemplate.update("delete from interview_time_ranges where posting_id = ?", postingId);
			jdbcTemplate.update("delete from questions where posting_id = ?", postingId);
			jdbcTemplate.update("delete from positions where posting_id = ?", postingId);
			jdbcTemplate.update("delete from postings where id = ?", postingId);
		}
		if (organization != null) {
			jdbcTemplate.update("delete from members where organization_id = ?", organization.getId());
			jdbcTemplate.update("delete from organizations where id = ?", organization.getId());
		}
		userIds.forEach(id -> jdbcTemplate.update("delete from users where id = ?", id));
		if (school != null) {
			jdbcTemplate.update("delete from schools where id = ?", school.getId());
		}
	}

	@Test
	@DisplayName("운영진이 아니면 COMMON_403을 던진다")
	void rejectsNonOperator() {
		Posting posting = publishedPosting("권한 확인용");

		assertThatThrownBy(() -> postingService.updatePosting(other.getId(), posting.getId(), withTitle("수정")))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.FORBIDDEN);
	}

	@Test
	@DisplayName("DRAFT 공고를 updatePosting하면 POSTING_409(NOT_PUBLISHED)를 던진다")
	void rejectsDraftPosting() {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput("아직 비공개"));
		postingIds.add(posting.getId());

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(), withTitle("수정")))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.NOT_PUBLISHED.name());
			});
	}

	@Test
	@DisplayName("ENDED 공고를 updatePosting하면 POSTING_409(POSTING_ENDED)를 던진다")
	void rejectsEndedPosting() {
		Posting posting = endedPosting("종료된 공고");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(), withTitle("수정")))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.POSTING_ENDED.name());
			});
	}

	@Test
	@DisplayName("1단계(기본 정보) 필드를 바꿔도 상태(RECRUITING)는 그대로 유지된다")
	void keepsStatusAndUpdatesTitle() {
		Posting posting = publishedPosting("상태 유지용");

		Posting updated = postingService.updatePosting(operator.getId(), posting.getId(), withTitle("바뀐 제목"));

		assertThat(updated.getStatus()).isEqualTo(PostingStatus.RECRUITING);
		assertThat(updated.getTitle()).isEqualTo("바뀐 제목");
	}

	@Test
	@DisplayName("2단계(모집 일정) 발표 예정일을 바꿀 수 있다")
	void updatesResultSchedule() {
		Posting posting = publishedPosting("발표 예정일 수정용");
		LocalDateTime recruitEndAt = posting.getRecruitEndAt();
		LocalDateTime newDocResultScheduledAt = recruitEndAt.plusDays(5);
		LocalDateTime newFinalResultScheduledAt = recruitEndAt.plusDays(9);

		Posting updated = postingService.updatePosting(operator.getId(), posting.getId(),
			withResultSchedule(newDocResultScheduledAt, newFinalResultScheduledAt));

		assertThat(updated.getDocResultScheduledAt()).isEqualTo(newDocResultScheduledAt);
		assertThat(updated.getFinalResultScheduledAt()).isEqualTo(newFinalResultScheduledAt);
	}

	@Test
	@DisplayName("최종 결과 발표 예정일을 모집 종료보다 앞선 시각으로 바꾸면 POSTING_400이고, 실제로는 저장되지 않는다(롤백)")
	void rejectsFullValidationFailureAndSavesNothing() {
		Posting posting = publishedPosting("전체 검증용");
		LocalDateTime recruitEndAt = posting.getRecruitEndAt();
		LocalDateTime originalFinalResultScheduledAt = posting.getFinalResultScheduledAt();

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withResultSchedule(null, recruitEndAt.minusDays(1))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(PostingErrorCode.INVALID_INPUT);

		Posting unchanged = postingRepository.findById(posting.getId()).orElseThrow();
		assertThat(unchanged.getFinalResultScheduledAt()).isEqualTo(originalFinalResultScheduledAt);
	}

	@Test
	@DisplayName("positions/hasInterview/questions를 보내도 무시되고 반영되지 않는다")
	void ignoresPositionsInterviewAndQuestionsFields() {
		Posting posting = publishedPosting("3단계 이상 무시 확인용");
		Position originalPosition = positionRepository.findAllByPostingOrderBySortOrder(posting).get(0);
		Question originalQuestion = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0);

		postingService.updatePosting(operator.getId(), posting.getId(),
			withIgnoredFields(List.of(new PositionInput(null, "무시됨", 1, 0)), true,
				List.of(new QuestionInput(null, QuestionType.TEXT, "무시됨", null, true, 500, null, 0))));

		List<Position> positions = positionRepository.findAllByPostingOrderBySortOrder(posting);
		List<Question> questions = questionRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(positions).hasSize(1);
		assertThat(positions.get(0).getId()).isEqualTo(originalPosition.getId());
		assertThat(positions.get(0).getName()).isEqualTo(originalPosition.getName());
		assertThat(questions).hasSize(1);
		assertThat(questions.get(0).getId()).isEqualTo(originalQuestion.getId());
		assertThat(questions.get(0).getTitle()).isEqualTo(originalQuestion.getTitle());
	}

	@Test
	@DisplayName("이미 지난 recruitStartAt을 바꾸려 하면 COMMON_400을 던진다")
	void rejectsChangingAlreadyPassedRecruitStartAt() {
		Posting posting = publishedPosting("모집 시작 확인용");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withRecruitStartAt(LocalDateTime.now(LocalDateTimeScalar.ZONE).plusDays(1))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("recruitEndAt을 지난 시각으로 바꾸려 하면 COMMON_400을 던진다")
	void rejectsChangingRecruitEndAtToPast() {
		Posting posting = publishedPosting("모집 종료 확인용");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withRecruitEndAt(LocalDateTime.now(LocalDateTimeScalar.ZONE).minusDays(1))))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	private Posting publishedPosting(String title) {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput(title));
		postingIds.add(posting.getId());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		return postingService.publish(operator.getId(), posting.getId());
	}

	private Posting endedPosting(String title) {
		Posting posting = publishedPosting(title);
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_REVIEW);
		// confirmDocResult/confirmFinalResult는 @Modifying이라 트랜잭션이 있어야 함. 이 테스트 클래스는
		// @Transactional이 없어서 (updatePosting의 진짜 롤백을 봐야 해서) 여기서만 직접 트랜잭션을 열어 줌
		new TransactionTemplate(transactionManager)
			.executeWithoutResult(status -> postingRepository.confirmDocResult(posting.getId(), LocalDateTime.now()));
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.DOC_RESULT_NOTICE);
		new TransactionTemplate(transactionManager)
			.executeWithoutResult(status -> postingRepository.confirmFinalResult(posting.getId(), LocalDateTime.now()));
		postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.FINAL_RESULT);
		return postingService.advanceStatus(operator.getId(), posting.getId(), PostingStatus.ENDED);
	}

	private User saveUser(String name) {
		String phone = "0109" + String.format("%07d", ThreadLocalRandom.current().nextInt(10_000_000));
		User user = userRepository.save(User.create(phone, "encoded", name, false, LocalDateTime.now()));
		userIds.add(user.getId());
		return user;
	}

	// 1 title, 2 content, 3 semester, 4 region, 5 fee, 6 allowEnrolled, 7 allowOnLeave, 8 eligibilityNote,
	// 9 activityStartedOn, 10 activityEndedOn, 11 recruitStartAt, 12 recruitEndAt, 13 images,
	// 14 noPosition, 15 positions, 16 hasInterview, 17 interviewMinutes, 18 breakMinutes,
	// 19 assignRule, 20 maxApplicantsPerInterview, 21 maxParallelInterviews, 22 interviewTimeRanges,
	// 23 docScorePerQuestion, 24 questions, 25 profilePhotoRequired, 26 docResultScheduledAt, 27 finalResultScheduledAt
	private PostingDraftInput basicInput(String title) {
		LocalDateTime recruitEndAt = LocalDateTime.now(LocalDateTimeScalar.ZONE).plusDays(7);
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"), ArgumentValue.ofNullable("서울"),
			ArgumentValue.ofNullable("무료"), true, false, null,
			null, null, LocalDateTime.now(LocalDateTimeScalar.ZONE), recruitEndAt, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, recruitEndAt.plusDays(3), recruitEndAt.plusDays(7));
	}

	private PostingDraftInput withTitle(String title) {
		return new PostingDraftInput(title, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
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

	// positions/hasInterview/questions를 같이 보내도 updatePosting에서는 무시되는지 확인하는 테스트용
	private PostingDraftInput withIgnoredFields(List<PositionInput> positions, boolean hasInterview,
		List<QuestionInput> questions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			false, positions,
			hasInterview, null, null, null, null, null, null,
			true, questions, null, null, null);
	}

	private PostingDraftInput withResultSchedule(LocalDateTime docResultScheduledAt,
		LocalDateTime finalResultScheduledAt) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, docResultScheduledAt, finalResultScheduledAt);
	}

	private PostingDraftInput withRecruitStartAt(LocalDateTime recruitStartAt) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, recruitStartAt, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

	private PostingDraftInput withRecruitEndAt(LocalDateTime recruitEndAt) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, recruitEndAt, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, null, null);
	}

}
