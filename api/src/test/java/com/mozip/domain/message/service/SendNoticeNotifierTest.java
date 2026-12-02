package com.mozip.domain.message.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.dto.AnswerInput;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.dto.PostingDraftInput;
import com.mozip.domain.posting.dto.QuestionInput;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.QuestionType;
import com.mozip.domain.posting.repository.QuestionRepository;
import com.mozip.domain.posting.service.PostingService;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;

// MessageNotifier/MessageMailQueue를 목으로 바꿔 sendNotice가 둘을 어떻게 부르는지 확인.
// 큐 적재 실패 시 실제로 롤백되는지 보려면 sendNotice의 @Transactional 경계가 진짜 커밋/롤백을 해야 해서
// @Transactional을 안 붙임(MessageGraphqlControllerTest와 같은 이유). 만든 행은 @AfterEach에서 지움
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SendNoticeNotifierTest {

	@Autowired
	private MessageService messageService;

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
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private MessageNotifier messageNotifier;

	@MockitoBean
	private MessageMailQueue messageMailQueue;

	private final List<Long> userIds = new ArrayList<>();
	private Long operatorId;
	private Long organizationId;
	private Long postingId;
	private Long questionId;
	private Long schoolId;

	@BeforeEach
	void setUp() {
		User operator = saveUser("운영진");
		Organization organization = organizationRepository.save(
			Organization.create("공지 테스트 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));
		School school = schoolRepository.save(
			School.create("공지 테스트대학교 " + ThreadLocalRandom.current().nextInt(1_000_000), null));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("공지 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());

		operatorId = operator.getId();
		organizationId = organization.getId();
		postingId = posting.getId();
		questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();
		schoolId = school.getId();
	}

	@AfterEach
	void cleanUp() {
		if (postingId != null) {
			jdbcTemplate.update(
				"delete from message_deliveries where message_id in (select id from messages where posting_id = ?)",
				postingId);
			jdbcTemplate.update("delete from messages where posting_id = ?", postingId);
			jdbcTemplate.update(
				"delete from answers where application_id in (select id from applications where posting_id = ?)",
				postingId);
			jdbcTemplate.update("delete from applications where posting_id = ?", postingId);
			jdbcTemplate.update("delete from questions where posting_id = ?", postingId);
			jdbcTemplate.update("delete from postings where id = ?", postingId);
		}
		if (organizationId != null) {
			jdbcTemplate.update("delete from members where organization_id = ?", organizationId);
			jdbcTemplate.update("delete from organizations where id = ?", organizationId);
		}
		userIds.forEach(userId -> jdbcTemplate.update("delete from users where id = ?", userId));
		if (schoolId != null) {
			jdbcTemplate.update("delete from schools where id = ?", schoolId);
		}
	}

	@Test
	@DisplayName("이메일 경고가 있는 지원자는 메일 대상에서 빠지지만 MOZIP 알림 대상에는 전원 포함된다")
	@SuppressWarnings("unchecked")
	void notifiesAllButMailsOnlySendable() {
		Application ok = submitApplication("정상", "ok@gmail.com");
		Application warned = submitApplication("경고", "typo@gmai.com");

		Message message = messageService.sendNotice(operatorId, postingId, MessageTarget.ALL, "제목", "본문");

		ArgumentCaptor<List<Application>> notifyCaptor = ArgumentCaptor.forClass(List.class);
		verify(messageNotifier).notifyNotice(eq(message), notifyCaptor.capture());
		assertThat(notifyCaptor.getValue()).extracting(Application::getId)
			.containsExactlyInAnyOrder(ok.getId(), warned.getId());

		ArgumentCaptor<List<MessageDelivery>> mailCaptor = ArgumentCaptor.forClass(List.class);
		verify(messageMailQueue).enqueue(eq(message), mailCaptor.capture());
		assertThat(mailCaptor.getValue()).extracting(delivery -> delivery.getApplication().getId())
			.containsExactly(ok.getId());
	}

	@Test
	@DisplayName("받는 사람 전원이 이메일 경고면 메일 작업은 넣지 않고 MOZIP 알림만 전원에게 보낸다")
	@SuppressWarnings("unchecked")
	void notifiesOnlyWhenNoneMailable() {
		Application noEmail = submitApplication("이메일없음", null);
		Application warned = submitApplication("경고", "typo@gmai.com");

		Message message = messageService.sendNotice(operatorId, postingId, MessageTarget.ALL, "제목", "본문");

		ArgumentCaptor<List<Application>> notifyCaptor = ArgumentCaptor.forClass(List.class);
		verify(messageNotifier).notifyNotice(eq(message), notifyCaptor.capture());
		assertThat(notifyCaptor.getValue()).extracting(Application::getId)
			.containsExactlyInAnyOrder(noEmail.getId(), warned.getId());
		verify(messageMailQueue, never()).enqueue(any(), any());
	}

	@Test
	@DisplayName("메일 작업 적재에 실패하면 전부 롤백되어 Message와 MessageDelivery가 남지 않는다")
	void rollsBackWhenMailQueueFails() {
		submitApplication("정상", "ok@gmail.com");
		doThrow(new RuntimeException("큐 적재 실패")).when(messageMailQueue).enqueue(any(), any());

		assertThatThrownBy(() -> messageService.sendNotice(operatorId, postingId, MessageTarget.ALL, "제목", "본문"))
			.isInstanceOf(RuntimeException.class);

		assertThat(jdbcTemplate.queryForObject("select count(*) from messages where posting_id = ?", Integer.class,
			postingId)).isZero();
		assertThat(jdbcTemplate.queryForObject(
			"select count(*) from message_deliveries where message_id in (select id from messages where posting_id = ?)",
			Integer.class, postingId)).isZero();
	}

	private Application submitApplication(String name, String contactEmail) {
		User applicant = saveUser(name);
		jdbcTemplate.update("update users set school_id = ?, contact_email = ? where id = ?", schoolId, contactEmail,
			applicant.getId());
		Application application = applicationService.saveDraft(applicant.getId(), postingId,
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null, null, null, null));
		applicationService.submit(applicant.getId(), application.getId());
		return application;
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
			null, null, LocalDateTime.now(), LocalDateTime.now().plusDays(7), null,
			null, null,
			null, null, null, null, null, null, null,
			null, null, null, LocalDateTime.now().plusDays(10), LocalDateTime.now().plusDays(14));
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

}
