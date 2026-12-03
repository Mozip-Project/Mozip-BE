package com.mozip.domain.notification.controller;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.graphql.test.autoconfigure.tester.AutoConfigureHttpGraphQlTester;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.graphql.data.ArgumentValue;
import org.springframework.graphql.test.tester.HttpGraphQlTester;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.dto.AnswerInput;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.service.ApplicationService;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.service.NotificationService;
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
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.security.cookie.AuthCookieManager;
import com.mozip.global.security.jwt.JwtProvider;

// 서비스 테스트로는 리졸버 배선(role nullable 처리)을 못 잡아서 실제 GraphQL 요청으로 확인
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureHttpGraphQlTester
class NotificationGraphqlControllerTest {

	@Autowired
	private HttpGraphQlTester graphQlTester;

	@Autowired
	private JwtProvider jwtProvider;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private NotificationService notificationService;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private PostingService postingService;

	@Autowired
	private QuestionRepository questionRepository;

	@Autowired
	private ApplicationService applicationService;

	@Autowired
	private MessageRepository messageRepository;

	@Autowired
	private MessageDeliveryRepository messageDeliveryRepository;

	private User user;

	@BeforeEach
	void setUp() {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
		user = userRepository.save(User.create(phone, "encoded", "지원자", false, LocalDateTime.now()));
	}

	@Test
	@DisplayName("role 없이 notifications를 조회하면 지원자/운영진 알림이 같이 최신순으로 내려온다")
	void queriesNotificationsWithoutRole() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "지원자 알림", null);
		notificationService.send(user.getId(), NotificationType.EVALUATION_REQUEST, null, "운영진 알림", null);

		asUser(user).document("{ notifications(page: 0, size: 20) { title } }")
			.execute()
			.path("notifications")
			.entityList(Object.class)
			.hasSize(2);
	}

	@Test
	@DisplayName("각 알림의 unreadCount는 role 없이 섞여 있어도 자기 탭 기준으로 센다")
	void queriesUnreadCountPerNotification() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "지원자 알림 1", null);
		notificationService.send(user.getId(), NotificationType.FINAL_RESULT, null, "지원자 알림 2", null);
		notificationService.send(user.getId(), NotificationType.EVALUATION_REQUEST, null, "운영진 알림", null);

		asUser(user).document("""
			{
				notifications(page: 0, size: 20) {
					type
					unreadCount
				}
			}
			""")
			.execute()
			.path("notifications[?(@.type == 'EVALUATION_REQUEST')].unreadCount")
			.entityList(Integer.class)
			.containsExactly(1)
			.path("notifications[?(@.type == 'DOC_RESULT')].unreadCount")
			.entityList(Integer.class)
			.containsExactly(2);
	}

	@Test
	@DisplayName("updateNotificationSettings로 marketingAgreed를 켜면 notificationSettings와 me.marketingAgreed가 같이 바뀐다")
	void updateNotificationSettingsTurnsOnMarketingAgreed() {
		asUser(user).document("""
			mutation {
				updateNotificationSettings(input: { notifyResult: true, notifyScrap: true, notifyOperator: true, marketingAgreed: true }) {
					marketingAgreed
					marketingAgreedAt
				}
			}
			""")
			.execute()
			.path("updateNotificationSettings.marketingAgreed").entity(Boolean.class).isEqualTo(true);

		asUser(user).document("{ me { marketingAgreed notificationSettings { marketingAgreed } } }")
			.execute()
			.path("me.marketingAgreed").entity(Boolean.class).isEqualTo(true)
			.path("me.notificationSettings.marketingAgreed").entity(Boolean.class).isEqualTo(true);
	}

	@Test
	@DisplayName("updateNotificationSettings에 marketingAgreed를 생략하면 기존 값을 유지한다")
	void updateNotificationSettingsOmittingMarketingAgreedKeepsCurrentValue() {
		asUser(user).document("""
			mutation {
				updateNotificationSettings(input: { notifyResult: true, notifyScrap: true, notifyOperator: true }) {
					marketingAgreed
				}
			}
			""")
			.execute()
			.path("updateNotificationSettings.marketingAgreed").entity(Boolean.class).isEqualTo(false);
	}

	@Test
	@DisplayName("messageId가 있는 알림은 message로 연결되고, 받는 사람 이메일이 담긴 deliveries는 그 공고 단체 운영진이 아니면 빈 배열이다")
	void notificationMessageLinksButHidesDeliveriesFromNonOperator() {
		User operator = saveUser("운영진");
		Organization organization = organizationRepository.save(
			Organization.create("알림 메시지 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		memberRepository.save(Member.create(organization, operator, null, MemberRole.REPRESENTATIVE));

		Posting posting = postingService.saveDraft(operator.getId(), organization.getId(), null,
			basicInput("알림 메시지 공고 " + System.nanoTime()));
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(), withNoPosition());
		postingService.saveDraft(operator.getId(), organization.getId(), posting.getId(),
			withQuestions(List.of(new QuestionInput(null, QuestionType.TEXT, "자기소개", null, true, 500, null, 0))));
		postingService.publish(operator.getId(), posting.getId());
		Long questionId = questionRepository.findAllByPostingOrderBySortOrder(posting).get(0).getId();

		// 공지를 받는 다른 지원자의 지원서와 전달 내역(이메일이 담겨 있어 노출되면 안 되는 부분)
		Application otherApplicantApplication = applicationService.saveDraft(saveUser("다른지원자").getId(), posting.getId(),
			new ApplicationInput(null, List.of(new AnswerInput(questionId, "답변", null)), null, null, null, null));
		Message message = messageRepository.save(
			Message.createNoticeSending(posting, operator, MessageTarget.ALL, "공지 제목", "공지 본문"));
		messageDeliveryRepository.save(
			MessageDelivery.create(message, otherApplicantApplication, "other-applicant@test.com"));

		// user(알림 수신자, 이 공지를 받은 지원자 본인)와 operator(그 단체 운영진) 둘 다 같은 메시지를 가리키는 알림을 받음
		notificationService.send(user.getId(), NotificationType.POSTING_NOTICE, organization.getId(), message.getId(),
			"새 공지가 도착했어요", null);
		notificationService.send(operator.getId(), NotificationType.EVALUATION_REQUEST, organization.getId(),
			message.getId(), "공지 발송 완료", null);

		String query = """
			{
				notifications(page: 0, size: 20) {
					title
					message { subject body deliveries { email } }
				}
			}
			""";

		asUser(user).document(query)
			.execute()
			.path("notifications[0].message.subject").entity(String.class).isEqualTo("공지 제목")
			.path("notifications[0].message.body").entity(String.class).isEqualTo("공지 본문")
			.path("notifications[0].message.deliveries").entityList(Object.class).hasSize(0);

		// 운영진은 같은 메시지의 deliveries를 그대로 봄
		asUser(operator).document(query)
			.execute()
			.path("notifications[0].message.deliveries[0].email").entity(String.class)
			.isEqualTo("other-applicant@test.com");
	}

	@Test
	@DisplayName("messageId가 없는 알림은 message가 null이다")
	void notificationWithoutMessageIdHasNullMessage() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "결과 안내", null);

		asUser(user).document("{ notifications(page: 0, size: 20) { message { subject } } }")
			.execute()
			.path("notifications[0].message").valueIsNull();
	}

	private User saveUser(String name) {
		String phone = "010" + ThreadLocalRandom.current().nextInt(10_000_000, 99_999_999);
		return userRepository.save(User.create(phone, "encoded", name, false, LocalDateTime.now()));
	}

	private PostingDraftInput basicInput(String title) {
		return new PostingDraftInput(title, "본문", ArgumentValue.ofNullable("2026-2"),
			ArgumentValue.ofNullable("서울"), ArgumentValue.ofNullable("무료"), true, false, null,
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

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		// MockMvc는 Cookie 헤더 문자열을 파싱하지 않으므로 WebTestClient의 쿠키로 전달
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
