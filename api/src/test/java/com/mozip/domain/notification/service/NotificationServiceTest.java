package com.mozip.domain.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.notification.dto.NotificationRequest;
import com.mozip.domain.notification.entity.Notification;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.exception.NotificationErrorCode;
import com.mozip.domain.user.dto.NotificationSettings;
import com.mozip.domain.user.entity.Role;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class NotificationServiceTest {

	@Autowired
	private NotificationService notificationService;

	@Autowired
	private UserRepository userRepository;

	private User user;

	@BeforeEach
	void setUp() {
		user = userRepository.save(
			User.create("01011110001", "encoded", "테스트", false, LocalDateTime.now()));
	}

	@Test
	@DisplayName("알림 설정이 꺼져 있으면 그 설정을 따르는 type은 저장하지 않는다")
	void skipsWhenSettingOff() {
		user.updateNotificationSettings(true, false, true, user.isMarketingAgreed(), LocalDateTime.now());

		notificationService.send(user.getId(), NotificationType.SCRAP_OPEN, null, "스크랩한 공고가 열렸어요", null);

		List<Notification> notifications = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10);
		assertThat(notifications).isEmpty();
	}

	@Test
	@DisplayName("설정과 상관없이 항상 보내는 type은 설정이 꺼져 있어도 저장한다")
	void alwaysSendsRegardlessOfSetting() {
		user.updateNotificationSettings(false, false, false, user.isMarketingAgreed(), LocalDateTime.now());

		notificationService.send(user.getId(), NotificationType.POSTING_NOTICE, null, "공고가 올라왔어요", null);

		List<Notification> notifications = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10);
		assertThat(notifications).hasSize(1);
	}

	@Test
	@DisplayName("notifications는 role 탭에 해당하는 type만 최신순으로 페이지 크기만큼 반환한다")
	void notificationsOrderedByLatestWithPaging() throws InterruptedException {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "서류 결과 1", null);
		Thread.sleep(5);
		notificationService.send(user.getId(), NotificationType.FINAL_RESULT, null, "서류 결과 2", null);
		Thread.sleep(5);
		notificationService.send(user.getId(), NotificationType.SCRAP_OPEN, null, "서류 결과 3", null);
		// 운영진 탭이라 지원자 목록에는 안 들어가야 함
		notificationService.send(user.getId(), NotificationType.EVALUATION_REQUEST, null, "운영진 알림", null);

		List<Notification> page = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 2);

		assertThat(page).hasSize(2);
		assertThat(page.get(0).getTitle()).isEqualTo("서류 결과 3");
		assertThat(page.get(1).getTitle()).isEqualTo("서류 결과 2");
	}

	@Test
	@DisplayName("role 없이 조회하면 지원자/운영진 탭 알림이 같이 나오고, 다른 회원 알림은 안 섞인다")
	void notificationsWithoutRoleIncludesBothTabsAndExcludesOthers() throws InterruptedException {
		User other = userRepository.save(User.create("01011110003", "encoded", "다른회원", false, LocalDateTime.now()));
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "지원자 알림", null);
		Thread.sleep(5);
		notificationService.send(user.getId(), NotificationType.EVALUATION_REQUEST, null, "운영진 알림", null);
		notificationService.send(other.getId(), NotificationType.DOC_RESULT, null, "남의 알림", null);

		List<Notification> all = notificationService.notifications(user.getId(), null, 0, 10);

		assertThat(all).extracting(Notification::getTitle).containsExactly("운영진 알림", "지원자 알림");
	}

	@Test
	@DisplayName("본인 알림만 읽음 처리할 수 있다")
	void marksOwnNotificationsRead() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "서류 결과", null);
		Long notificationId = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0).getId();

		notificationService.markRead(user.getId(), List.of(notificationId));

		Notification notification = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0);
		assertThat(notification.isRead()).isTrue();
	}

	@Test
	@DisplayName("요청한 id 중 본인 알림이 아닌 게 섞여 있으면 NOTIFICATION_403을 던지고 전부 읽음 처리하지 않는다")
	void rejectsMarkingOthersNotificationRead() {
		User other = userRepository.save(User.create("01011110002", "encoded", "다른회원", false, LocalDateTime.now()));
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "내 알림", null);
		notificationService.send(other.getId(), NotificationType.DOC_RESULT, null, "남의 알림", null);

		Long myId = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0).getId();
		Long otherId = notificationService.notifications(other.getId(), Role.APPLICANT, 0, 10).get(0).getId();

		assertThatThrownBy(() -> notificationService.markRead(user.getId(), List.of(myId, otherId)))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(NotificationErrorCode.FORBIDDEN);

		Notification mine = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0);
		assertThat(mine.isRead()).isFalse();
	}

	@Test
	@DisplayName("요청한 id에 본인 알림이 중복으로 섞여 있어도 거부하지 않고 읽음 처리한다")
	void allowsDuplicateIdsOfOwnNotification() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "내 알림", null);
		Long myId = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0).getId();

		notificationService.markRead(user.getId(), List.of(myId, myId));

		Notification notification = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0);
		assertThat(notification.isRead()).isTrue();
	}

	@Test
	@DisplayName("page가 음수거나 size가 범위를 벗어나면 COMMON_400을 던진다")
	void rejectsInvalidPageOrSize() {
		assertThatThrownBy(() -> notificationService.notifications(user.getId(), Role.APPLICANT, -1, 10))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);

		assertThatThrownBy(() -> notificationService.notifications(user.getId(), Role.APPLICANT, 0, 0))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);

		assertThatThrownBy(() -> notificationService.notifications(user.getId(), Role.APPLICANT, 0, 51))
			.isInstanceOf(BusinessException.class)
			.extracting(e -> ((BusinessException)e).getErrorCode())
			.isEqualTo(CommonErrorCode.INVALID_INPUT);
	}

	@Test
	@DisplayName("존재하지 않는 organizationId를 주면 호출자 버그로 보고 IllegalArgumentException을 던진다")
	void rejectsOrganizationIdNotFound() {
		assertThatThrownBy(
			() -> notificationService.send(user.getId(), NotificationType.DOC_RESULT, 999_999L, "내 알림", null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("존재하지 않는 userId를 주면 호출자 버그로 보고 IllegalArgumentException을 던진다")
	void rejectsUserIdNotFound() {
		assertThatThrownBy(
			() -> notificationService.send(999_999L, NotificationType.DOC_RESULT, null, "내 알림", null))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("title이 컬럼 길이(200자)를 넘으면 IllegalArgumentException을 던지고 저장하지 않는다")
	void rejectsTooLongTitle() {
		String tooLong = "가".repeat(201);

		assertThatThrownBy(
			() -> notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, tooLong, null))
			.isInstanceOf(IllegalArgumentException.class);

		assertThat(notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10)).isEmpty();
	}

	@Test
	@DisplayName("linkUrl이 컬럼 길이(500자)를 넘으면 IllegalArgumentException을 던진다")
	void rejectsTooLongLinkUrl() {
		String tooLong = "https://mo-zip.com/" + "a".repeat(500);

		assertThatThrownBy(
			() -> notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "제목", tooLong))
			.isInstanceOf(IllegalArgumentException.class);
	}

	// applicationId는 applications 테이블을 참조하는 FK라 실제 지원서 id가 필요함. 그 값을 쓰는 치환까지는
	// NotificationGraphqlControllerTest에서 실제 지원서로 확인하고, 여기서는 messageId(FK 없음)만으로 묶어
	// 보내는 동작만 봄
	@Test
	@DisplayName("sendAll은 여러 명에게 한 번에 보내고, 알림 설정이 꺼진 사람은 건너뛴다")
	void sendAllSendsToManyAndSkipsSettingOff() {
		User another = userRepository.save(User.create("01011110004", "encoded", "다른회원", false, LocalDateTime.now()));
		another.updateNotificationSettings(false, true, true, another.isMarketingAgreed(), LocalDateTime.now());

		notificationService.sendAll(List.of(
			new NotificationRequest(user.getId(), NotificationType.DOC_RESULT, null, 10L, null, "서류 결과", null),
			new NotificationRequest(another.getId(), NotificationType.DOC_RESULT, null, 10L, null, "서류 결과", null)));

		List<Notification> mine = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10);
		assertThat(mine).hasSize(1);
		assertThat(mine.get(0).getMessageId()).isEqualTo(10L);
		assertThat(notificationService.notifications(another.getId(), Role.APPLICANT, 0, 10)).isEmpty();
	}

	@Test
	@DisplayName("sendAll에 빈 목록을 주면 아무 것도 하지 않는다")
	void sendAllDoesNothingWhenEmpty() {
		notificationService.sendAll(List.of());

		assertThat(notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10)).isEmpty();
	}

	@Test
	@DisplayName("sendAll 중 한 건이라도 회원을 찾을 수 없으면 전부 저장하지 않는다")
	void sendAllThrowsAndSavesNothingWhenOneUserMissing() {
		assertThatThrownBy(() -> notificationService.sendAll(List.of(
			new NotificationRequest(user.getId(), NotificationType.DOC_RESULT, null, null, null, "서류 결과", null),
			new NotificationRequest(999_999L, NotificationType.DOC_RESULT, null, null, null, "서류 결과", null))))
			.isInstanceOf(IllegalArgumentException.class);

		assertThat(notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10)).isEmpty();
	}

	@Test
	@DisplayName("알림 설정을 변경하면 변경된 값을 반환한다")
	void updatesSettings() {
		NotificationSettings updated = notificationService.updateSettings(user.getId(), false, true, false, null);

		assertThat(updated.notifyResult()).isFalse();
		assertThat(updated.notifyScrap()).isTrue();
		assertThat(updated.notifyOperator()).isFalse();
	}

	@Test
	@DisplayName("marketingAgreed를 false에서 true로 바꾸면 값과 marketingAgreedAt이 갱신된다 (켜기)")
	void turnsOnMarketingAgreed() {
		LocalDateTime before = backdateMarketingAgreedAt();

		NotificationSettings updated = notificationService.updateSettings(user.getId(), true, true, true, true);

		assertThat(updated.marketingAgreed()).isTrue();
		assertThat(updated.marketingAgreedAt()).isAfter(before);
		assertThat(user.getMarketingAgreedAt()).isAfter(before);
	}

	@Test
	@DisplayName("이미 동의한 상태에서 false로 바꾸면 철회로 처리되고 marketingAgreedAt이 갱신된다 (끄기)")
	void turnsOffMarketingAgreed() {
		notificationService.updateSettings(user.getId(), true, true, true, true);
		LocalDateTime agreedAt = backdateMarketingAgreedAt();

		NotificationSettings updated = notificationService.updateSettings(user.getId(), true, true, true, false);

		assertThat(updated.marketingAgreed()).isFalse();
		assertThat(user.getMarketingAgreedAt()).isAfter(agreedAt);
	}

	@Test
	@DisplayName("marketingAgreed를 null로 보내면 기존 값과 marketingAgreedAt을 그대로 둔다")
	void keepsMarketingAgreedWhenNull() {
		boolean before = user.isMarketingAgreed();
		LocalDateTime beforeAt = user.getMarketingAgreedAt();

		NotificationSettings updated = notificationService.updateSettings(user.getId(), true, true, true, null);

		assertThat(updated.marketingAgreed()).isEqualTo(before);
		assertThat(user.getMarketingAgreedAt()).isEqualTo(beforeAt);
	}

	@Test
	@DisplayName("marketingAgreed를 기존과 같은 값으로 보내면 marketingAgreedAt을 바꾸지 않는다")
	void keepsMarketingAgreedAtWhenValueUnchanged() {
		boolean current = user.isMarketingAgreed();
		LocalDateTime beforeAt = user.getMarketingAgreedAt();

		NotificationSettings updated = notificationService.updateSettings(user.getId(), true, true, true, current);

		assertThat(updated.marketingAgreed()).isEqualTo(current);
		assertThat(user.getMarketingAgreedAt()).isEqualTo(beforeAt);
	}

	// LocalDateTime.now()의 시스템 시계 분해도가 낮아 바로 이어지는 호출끼리 같은 값이 나올 수 있어, 갱신 여부를
	// 확실히 구분하려고 하루 전으로 미리 당겨 둠
	private LocalDateTime backdateMarketingAgreedAt() {
		LocalDateTime before = user.getMarketingAgreedAt().minusDays(1);
		ReflectionTestUtils.setField(user, "marketingAgreedAt", before);
		return before;
	}

	@Test
	@DisplayName("unreadCount는 tab이 없으면 전체, 있으면 그 탭만 세고, 읽음 처리하면 줄어든다")
	void unreadCountCountsByTabAndDecreasesAfterMarkingRead() {
		notificationService.send(user.getId(), NotificationType.DOC_RESULT, null, "지원자 알림 1", null);
		notificationService.send(user.getId(), NotificationType.FINAL_RESULT, null, "지원자 알림 2", null);
		notificationService.send(user.getId(), NotificationType.EVALUATION_REQUEST, null, "운영진 알림", null);

		assertThat(notificationService.unreadCount(user.getId(), null)).isEqualTo(3);
		assertThat(notificationService.unreadCount(user.getId(), Role.APPLICANT)).isEqualTo(2);
		assertThat(notificationService.unreadCount(user.getId(), Role.OPERATOR)).isEqualTo(1);

		Long toRead = notificationService.notifications(user.getId(), Role.APPLICANT, 0, 10).get(0).getId();
		notificationService.markRead(user.getId(), List.of(toRead));

		assertThat(notificationService.unreadCount(user.getId(), null)).isEqualTo(2);
		assertThat(notificationService.unreadCount(user.getId(), Role.APPLICANT)).isEqualTo(1);
	}

}
