package com.mozip.domain.posting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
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
import com.mozip.domain.application.dto.AnswerInput;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.dto.InterviewTimeRangeInput;
import com.mozip.domain.posting.dto.PositionInput;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.dto.QuestionOptionsInput;
import com.mozip.domain.posting.entity.AssignRule;
import com.mozip.domain.posting.entity.InterviewTimeRange;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.entity.Question;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.exception.PostingConflictReason;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.InterviewTimeRangeRepository;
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
	private ApplicationService applicationService;

	@Autowired
	private PostingRepository postingRepository;

	@Autowired
	private PositionRepository positionRepository;

	@Autowired
	private QuestionRepository questionRepository;

	@Autowired
	private InterviewTimeRangeRepository interviewTimeRangeRepository;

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
	@DisplayName("제목을 바꿔도 상태(RECRUITING)는 그대로 유지된다")
	void keepsStatusAndUpdatesTitle() {
		Posting posting = publishedPosting("상태 유지용");

		Posting updated = postingService.updatePosting(operator.getId(), posting.getId(), withTitle("바뀐 제목"));

		assertThat(updated.getStatus()).isEqualTo(PostingStatus.RECRUITING);
		assertThat(updated.getTitle()).isEqualTo("바뀐 제목");
	}

	@Test
	@DisplayName("hasInterview를 바꾸면 POSTING_409(HAS_INTERVIEW_CHANGED)를 던진다")
	void rejectsHasInterviewChange() {
		Posting posting = publishedPosting("면접 여부 확인용");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(), withHasInterview(true)))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.HAS_INTERVIEW_CHANGED.name());
			});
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

	@Test
	@DisplayName("포지션을 전부 지워 필수 단계가 비면 POSTING_400을 던지고, 실제로는 저장되지 않는다(롤백)")
	void rejectsFullValidationFailureAndSavesNothing() {
		Posting posting = publishedPosting("전체 검증용");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withPositions(List.of())))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(PostingErrorCode.INVALID_INPUT);

		List<Position> remaining = positionRepository.findAllByPostingOrderBySortOrder(
			postingRepository.findById(posting.getId()).orElseThrow());
		assertThat(remaining).hasSize(1);
	}

	@Test
	@DisplayName("제출된 지원서가 있는데 포지션을 지우면 POSTING_409(HAS_SUBMITTED_APPLICATIONS)를 던진다")
	void rejectsDeletingPositionWithSubmittedApplications() {
		Posting posting = publishedPosting("포지션 삭제 거부용");
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplication(posting, position, question, "지원자1");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withPositions(List.of())))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.HAS_SUBMITTED_APPLICATIONS.name());
			});
	}

	@Test
	@DisplayName("제출된 지원서가 있어도 포지션 이름 변경과 추가는 허용되고, 기존 포지션 id는 유지된다")
	void allowsRenamingAndAddingPositionWithSubmittedApplications() {
		Posting posting = publishedPosting("포지션 변경 허용용");
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplication(posting, position, question, "지원자1");
		Long originalPositionId = position.getId();

		postingService.updatePosting(operator.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "서버", 1, 0), new PositionInput(null, "디자인", 1, 1))));

		List<Position> positions = positionRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(positions).hasSize(2);
		assertThat(positions.get(0).getId()).isEqualTo(originalPositionId);
		assertThat(positions.get(0).getName()).isEqualTo("서버");
		assertThat(positions.get(1).getName()).isEqualTo("디자인");
	}

	@Test
	@DisplayName("제출된 지원서가 있는데 문항을 지우면 POSTING_409(HAS_SUBMITTED_APPLICATIONS)를 던진다")
	void rejectsDeletingQuestionWithSubmittedApplications() {
		Posting posting = publishedPosting("문항 삭제 거부용");
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplication(posting, position, question, "지원자1");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withQuestions(List.of())))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.HAS_SUBMITTED_APPLICATIONS.name());
			});
	}

	@Test
	@DisplayName("제출된 지원서가 있는데 문항 유형을 바꾸면 POSTING_409(HAS_SUBMITTED_APPLICATIONS)를 던진다")
	void rejectsChangingQuestionTypeWithSubmittedApplications() {
		Posting posting = publishedPosting("문항 유형 변경 거부용");
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplication(posting, position, question, "지원자1");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.SINGLE_CHOICE, "자기소개", null, true, null,
				new QuestionOptionsInput(List.of("A", "B"), null, null, null), 0)))))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.HAS_SUBMITTED_APPLICATIONS.name());
			});
	}

	@Test
	@DisplayName("제출된 지원서가 있어도 문항 문구 변경과 추가는 허용되고, 기존 문항 id는 유지된다")
	void allowsChangingQuestionTextAndAddingWithSubmittedApplications() {
		Posting posting = publishedPosting("문항 변경 허용용");
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplication(posting, position, question, "지원자1");
		Long originalQuestionId = question.getId();

		postingService.updatePosting(operator.getId(), posting.getId(),
			withQuestions(List.of(
				new QuestionInput(null, QuestionType.TEXT, "자기소개(수정)", "바뀐 설명", false, 300, null, 0),
				new QuestionInput(null, QuestionType.TEXT, "지원 동기", null, true, 300, null, 1))));

		List<Question> questions = questionRepository.findAllByPostingOrderBySortOrder(posting);
		assertThat(questions).hasSize(2);
		assertThat(questions.get(0).getId()).isEqualTo(originalQuestionId);
		assertThat(questions.get(0).getTitle()).isEqualTo("자기소개(수정)");
		assertThat(questions.get(1).getTitle()).isEqualTo("지원 동기");
	}

	@Test
	@DisplayName("제출된 지원서가 없으면 포지션·문항 삭제도 모두 허용된다")
	void allowsDeletingPositionAndQuestionWithoutSubmittedApplications() {
		// 삭제해도 필수 단계(포지션·문항 1개 이상)가 깨지지 않도록 하나씩 더 추가해 둔 뒤, 원래(sortOrder 0) 것만 지움
		Posting posting = publishedPosting("지원서 없음 확인용");
		postingService.updatePosting(operator.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0), new PositionInput(null, "프론트", 1, 1))));
		postingService.updatePosting(operator.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0),
				new QuestionInput(null, QuestionType.TEXT, "지원 동기", null, true, 500, null, 1))));

		postingService.updatePosting(operator.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "프론트", 1, 1))));
		postingService.updatePosting(operator.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "지원 동기", null, true, 500, null, 1))));

		assertThat(positionRepository.findAllByPostingOrderBySortOrder(posting)).extracting(Position::getName)
			.containsExactly("프론트");
		assertThat(questionRepository.findAllByPostingOrderBySortOrder(posting)).extracting(Question::getTitle)
			.containsExactly("지원 동기");
	}

	@Test
	@DisplayName("제출된 지원서가 있는데 면접 시간대를 지우면 POSTING_409(HAS_SUBMITTED_APPLICATIONS)를 던진다")
	void rejectsDeletingInterviewTimeRangeWithSubmittedApplications() {
		LocalDate date = LocalDate.now().plusDays(10);
		Posting posting = publishedInterviewPosting("시간대 삭제 거부용", date, LocalTime.of(10, 0), LocalTime.of(12, 0));
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplicationWithAvailableTime(posting, position, question, date.atTime(10, 0), "지원자1");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withInterviewRanges(List.of())))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.HAS_SUBMITTED_APPLICATIONS.name());
			});
	}

	@Test
	@DisplayName("제출된 지원서가 있는데 면접 시간대를 좁히면 POSTING_409(HAS_SUBMITTED_APPLICATIONS)를 던진다")
	void rejectsShrinkingInterviewTimeRangeWithSubmittedApplications() {
		LocalDate date = LocalDate.now().plusDays(10);
		Posting posting = publishedInterviewPosting("시간대 축소 거부용", date, LocalTime.of(10, 0), LocalTime.of(12, 0));
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplicationWithAvailableTime(posting, position, question, date.atTime(10, 0), "지원자1");

		assertThatThrownBy(() -> postingService.updatePosting(operator.getId(), posting.getId(),
			withInterviewRanges(List.of(new InterviewTimeRangeInput(null, date, LocalTime.of(10, 30), LocalTime.of(12, 0), null)))))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException ex = (BusinessException)e;
				assertThat(ex.getErrorCode()).isEqualTo(PostingErrorCode.CONFLICT);
				assertThat(ex.getReason()).isEqualTo(PostingConflictReason.HAS_SUBMITTED_APPLICATIONS.name());
			});
	}

	@Test
	@DisplayName("제출된 지원서가 있어도 면접 시간대 확장과 추가는 허용되고, 기존 시간대 id는 유지된다")
	void allowsExpandingAndAddingInterviewTimeRangeWithSubmittedApplications() {
		LocalDate date = LocalDate.now().plusDays(10);
		Posting posting = publishedInterviewPosting("시간대 확장 허용용", date, LocalTime.of(10, 0), LocalTime.of(12, 0));
		Position position = onlyPosition(posting);
		Question question = onlyQuestion(posting);
		submitApplicationWithAvailableTime(posting, position, question, date.atTime(10, 0), "지원자1");
		Long originalRangeId = interviewTimeRangeRepository.findAllByPostingOrderByDateAscStartTimeAsc(posting)
			.get(0).getId();
		LocalDate newDate = date.plusDays(1);

		postingService.updatePosting(operator.getId(), posting.getId(),
			withInterviewRanges(List.of(
				new InterviewTimeRangeInput(null, date, LocalTime.of(9, 0), LocalTime.of(12, 30), null),
				new InterviewTimeRangeInput(null, newDate, LocalTime.of(9, 0), LocalTime.of(10, 0), null))));

		List<InterviewTimeRange> ranges = interviewTimeRangeRepository
			.findAllByPostingOrderByDateAscStartTimeAsc(posting);
		assertThat(ranges).hasSize(2);
		assertThat(ranges.get(0).getId()).isEqualTo(originalRangeId);
		assertThat(ranges.get(0).getStartTime()).isEqualTo(LocalTime.of(9, 0));
		assertThat(ranges.get(0).getEndTime()).isEqualTo(LocalTime.of(12, 30));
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

	private Posting publishedInterviewPosting(String title, LocalDate date, LocalTime startTime, LocalTime endTime) {
		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null, basicInput(title));
		postingIds.add(posting.getId());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withPositions(List.of(new PositionInput(null, "백엔드", 1, 0))));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withInterviewSetup(true, 20, 10, AssignRule.ALL_MEMBERS, 1, 1,
				List.of(new InterviewTimeRangeInput(null, date, startTime, endTime, List.of()))));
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

	private Application submitApplication(Posting posting, Position position, Question question, String name) {
		User applicant = saveUser(name);
		applicant.verifySchool(school);
		userRepository.save(applicant);
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(position.getId(), List.of(new AnswerInput(question.getId(), "답변", null)), null));
		return applicationService.submit(applicant.getId(), application.getId());
	}

	private Application submitApplicationWithAvailableTime(Posting posting, Position position, Question question,
		LocalDateTime availableTime, String name) {
		User applicant = saveUser(name);
		applicant.verifySchool(school);
		userRepository.save(applicant);
		Application application = applicationService.saveDraft(applicant.getId(), posting.getId(),
			new ApplicationInput(position.getId(), List.of(new AnswerInput(question.getId(), "답변", null)),
				List.of(availableTime)));
		return applicationService.submit(applicant.getId(), application.getId());
	}

	private Position onlyPosition(Posting posting) {
		return positionRepository.findAllByPostingOrderBySortOrder(posting).get(0);
	}

	private Question onlyQuestion(Posting posting) {
		return questionRepository.findAllByPostingOrderBySortOrder(posting).get(0);
	}

	private User saveUser(String name) {
		String phone = "0109" + String.format("%07d", ThreadLocalRandom.current().nextInt(10_000_000));
		User user = userRepository.save(User.create(phone, "encoded", name, false, LocalDateTime.now()));
		userIds.add(user.getId());
		return user;
	}

	private PostingDraftInput basicInput(String title) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"), ArgumentValue.ofNullable("서울"),
			ArgumentValue.ofNullable("무료"), true, false, null,
			null, null, LocalDateTime.now(LocalDateTimeScalar.ZONE), LocalDateTime.now(LocalDateTimeScalar.ZONE).plusDays(7),
			null,
			null, null,
			null, null, null, null, null, null, null,
			null, null);
	}

	private PostingDraftInput withTitle(String title) {
		return new PostingDraftInput(title, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null);
	}

	private PostingDraftInput withPositions(List<PositionInput> positions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			false, positions,
			null, null, null, null, null, null, null,
			null, null);
	}

	private PostingDraftInput withQuestions(List<QuestionInput> questions) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, null,
			true, questions);
	}

	private PostingDraftInput withHasInterview(boolean hasInterview) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			hasInterview, null, null, null, null, null, null,
			null, null);
	}

	private PostingDraftInput withInterviewSetup(Boolean hasInterview, Integer interviewMinutes, Integer breakMinutes,
		AssignRule assignRule, Integer maxApplicantsPerInterview, Integer maxParallelInterviews,
		List<InterviewTimeRangeInput> interviewTimeRanges) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			hasInterview, interviewMinutes, breakMinutes, assignRule, maxApplicantsPerInterview,
			maxParallelInterviews, interviewTimeRanges,
			null, null);
	}

	private PostingDraftInput withInterviewRanges(List<InterviewTimeRangeInput> interviewTimeRanges) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, null, null,
			null, null,
			null, null, null, null, null, null, interviewTimeRanges,
			null, null);
	}

	private PostingDraftInput withRecruitStartAt(LocalDateTime recruitStartAt) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, recruitStartAt, null, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null);
	}

	private PostingDraftInput withRecruitEndAt(LocalDateTime recruitEndAt) {
		return new PostingDraftInput(null, null, null, null, null, null, null, null,
			null, null, null, recruitEndAt, null,
			null, null,
			null, null, null, null, null, null, null,
			null, null);
	}

}
