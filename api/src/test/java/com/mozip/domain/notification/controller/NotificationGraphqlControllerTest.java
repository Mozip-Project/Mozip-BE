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
import org.springframework.graphql.test.tester.HttpGraphQlTester;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.domain.notification.dto.NotificationRequest;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.service.NotificationService;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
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
	private PostingRepository postingRepository;

	@Autowired
	private PositionRepository positionRepository;

	@Autowired
	private ApplicationRepository applicationRepository;

	@Autowired
	private MessageRepository messageRepository;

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
	@DisplayName("messageId가 있는 알림은 그 알림에 남긴 지원서 기준으로 {이름}/{포지션}을 치환한 메시지를 돌려준다")
	void queriesNotificationMessageWithSubstitution() {
		User sender = userRepository.save(User.create("01099990000", "encoded", "운영진", false, LocalDateTime.now()));
		Organization organization = organizationRepository.save(
			Organization.create("알림 메시지 단체 " + ThreadLocalRandom.current().nextInt(1_000_000), OrganizationType.CLUB,
				null, OrganizationScope.CAMPUS, null, true, null, null));
		Posting posting = postingRepository.save(Posting.create(organization, "알림 메시지 공고"));
		Position position = positionRepository.save(Position.create(posting, null, "프론트엔드", null, 0));
		Application application = applicationRepository.save(Application.create(posting, position, user));
		application.submit("{\"name\":\"홍길동\"}", LocalDateTime.now());
		applicationRepository.save(application);

		Message message = messageRepository.save(Message.createNoticeSending(posting, sender, MessageTarget.ALL,
			"{이름}님, {포지션} 공지", "{이름}님은 {포지션}에 지원하셨습니다."));

		notificationService.sendAll(List.of(new NotificationRequest(user.getId(), NotificationType.POSTING_NOTICE,
			organization.getId(), message.getId(), application.getId(), "단체명 새로운 공지가 도착했어요", null)));

		asUser(user).document("""
			{
				notifications(page: 0, size: 20) {
					message { subject body type target }
				}
			}
			""")
			.execute()
			.path("notifications[0].message.subject").entity(String.class).isEqualTo("홍길동님, 프론트엔드 공지")
			.path("notifications[0].message.body").entity(String.class).isEqualTo("홍길동님은 프론트엔드에 지원하셨습니다.")
			.path("notifications[0].message.type").entity(String.class).isEqualTo("NOTICE");
	}

	@Test
	@DisplayName("messageId가 없는 알림은 message가 null이다")
	void notificationWithoutMessageIdHasNullMessage() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "결과 안내", null);

		asUser(user).document("{ notifications(page: 0, size: 20) { message { subject } } }")
			.execute()
			.path("notifications[0].message").valueIsNull();
	}

	private HttpGraphQlTester asUser(User user) {
		String accessToken = jwtProvider.createAccessToken(user.getId(), Authority.USER);
		// MockMvc는 Cookie 헤더 문자열을 파싱하지 않으므로 WebTestClient의 쿠키로 전달
		return graphQlTester.mutate()
			.webTestClient(client -> client.defaultCookie(AuthCookieManager.ACCESS_TOKEN_COOKIE, accessToken))
			.build();
	}

}
