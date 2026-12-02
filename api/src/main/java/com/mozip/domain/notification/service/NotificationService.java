package com.mozip.domain.notification.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.notification.dto.NotificationRequest;
import com.mozip.domain.notification.entity.Notification;
import com.mozip.domain.notification.entity.NotificationType;
import com.mozip.domain.notification.event.NotificationCreatedEvent;
import com.mozip.domain.notification.exception.NotificationErrorCode;
import com.mozip.domain.notification.repository.NotificationRepository;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.user.dto.NotificationSettings;
import com.mozip.domain.user.entity.Role;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.exception.UserErrorCode;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;

// B의 inviteMember(INVITATION), assignReviewers(EVALUATION_REQUEST), 결과 안내(DOC_RESULT, FINAL_RESULT)에서 호출하는 연결 함수
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NotificationService {

	private static final int MAX_PAGE_SIZE = 50;
	// Notification 엔티티/DDL의 컬럼 길이와 맞춤 (db/ddl/001_#48_notification.sql)
	private static final int MAX_TITLE_LENGTH = 200;
	private static final int MAX_LINK_URL_LENGTH = 500;

	private final NotificationRepository notificationRepository;
	private final UserRepository userRepository;
	private final OrganizationRepository organizationRepository;
	private final ApplicationEventPublisher eventPublisher;

	@Transactional
	public void send(Long userId, NotificationType type, Long organizationId, String title, String linkUrl) {
		sendAll(List.of(new NotificationRequest(userId, type, organizationId, null, null, title, linkUrl)));
	}

	// 결과 안내처럼 알림이 가리키는 메시지가 있는 경우용 오버로드
	@Transactional
	public void send(Long userId, NotificationType type, Long organizationId, Long messageId, String title,
		String linkUrl) {
		sendAll(List.of(new NotificationRequest(userId, type, organizationId, messageId, null, title, linkUrl)));
	}

	// 결과 안내·공지처럼 한 메시지를 지원자 여러 명(수백 명)에게 한꺼번에 보낼 때 씀. 회원/단체 조회를 한 번에 묶어
	// 받는 사람 수만큼 쿼리가 나가지 않게 함. title/linkUrl/userId/organizationId/messageId는 모두 호출자(B)가
	// 만들거나 이미 검사한 값이라, 여기서 어긋나면 호출자의 버그다. 사용자가 고칠 수 있는 입력이 아니므로
	// BusinessException이 아니라 IllegalArgumentException으로 던진다 (code.md 예외 구분). send/sendAll이
	// inviteMember/assignReviewers/sendMessages 트랜잭션 안에서 불리므로 여기서 던지면 호출한 트랜잭션 전체가
	// 롤백된다 — title에 단체명/공고명을 넣는 호출자는 합쳐도 200자를 넘지 않는지 미리 확인해야 함
	@Transactional
	public void sendAll(List<NotificationRequest> requests) {
		if (requests.isEmpty()) {
			return;
		}
		requests.forEach(this::validateLengths);

		Map<Long, User> usersById = userRepository
			.findAllById(requests.stream().map(NotificationRequest::userId).distinct().toList())
			.stream()
			.collect(Collectors.toMap(User::getId, Function.identity()));
		Map<Long, Organization> organizationsById = organizationRepository
			.findAllById(requests.stream().map(NotificationRequest::organizationId).filter(Objects::nonNull)
				.distinct().toList())
			.stream()
			.collect(Collectors.toMap(Organization::getId, Function.identity()));

		List<Notification> toSave = new ArrayList<>();
		for (NotificationRequest request : requests) {
			User user = usersById.get(request.userId());
			if (user == null) {
				throw new IllegalArgumentException("알림 대상 회원을 찾을 수 없음: userId=" + request.userId());
			}
			if (!request.type().isAllowedFor(user)) {
				continue;
			}
			Organization organization = resolveOrganization(request.organizationId(), organizationsById);
			toSave.add(Notification.create(user, request.type(), organization, request.messageId(),
				request.applicationId(), request.title(), request.linkUrl()));
		}

		List<Notification> saved = notificationRepository.saveAll(toSave);
		// 커밋 전에 롤백되면 알림도 같이 사라져야 하므로, 실제 SSE/Redis 발행은 커밋 후(NotificationEventListener)에서 함
		for (Notification notification : saved) {
			Long broadcastOrganizationId = notification.getOrganization() == null ? null
				: notification.getOrganization().getId();
			eventPublisher.publishEvent(new NotificationCreatedEvent(notification.getId(),
				notification.getUser().getId(), notification.getType(), notification.getTitle(),
				notification.getLinkUrl(), broadcastOrganizationId, notification.getCreatedAt()));
		}
	}

	private void validateLengths(NotificationRequest request) {
		if (request.title() != null && request.title().length() > MAX_TITLE_LENGTH) {
			throw new IllegalArgumentException(
				"title이 %d자를 넘음: %d자".formatted(MAX_TITLE_LENGTH, request.title().length()));
		}
		if (request.linkUrl() != null && request.linkUrl().length() > MAX_LINK_URL_LENGTH) {
			throw new IllegalArgumentException(
				"linkUrl이 %d자를 넘음: %d자".formatted(MAX_LINK_URL_LENGTH, request.linkUrl().length()));
		}
	}

	// organizationId가 null이면 organization도 null. 존재하지 않는 id면 호출자의 버그라 IllegalArgumentException
	private Organization resolveOrganization(Long organizationId, Map<Long, Organization> organizationsById) {
		if (organizationId == null) {
			return null;
		}
		Organization organization = organizationsById.get(organizationId);
		if (organization == null) {
			throw new IllegalArgumentException("알림에 지정된 단체를 찾을 수 없음: organizationId=" + organizationId);
		}
		return organization;
	}

	// tab이 없으면 지원자/운영진 알림 전체를 최신순으로 반환
	public List<Notification> notifications(Long userId, Role tab, int page, int size) {
		if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("page", page)
				.addContext("size", size);
		}
		Pageable pageable = PageRequest.of(page, size);
		return tab == null
			? notificationRepository.findAllByUserIdOrderByCreatedAtDescIdDesc(userId, pageable)
			: notificationRepository.findAllByUserIdAndTypeInOrderByCreatedAtDescIdDesc(userId,
				NotificationType.byTab(tab), pageable);
	}

	// Notification.unreadCount 필드 배치 조회(컨트롤러)에서 씀. tab이 없으면 전체 개수
	public int unreadCount(Long userId, Role tab) {
		long count = tab == null
			? notificationRepository.countByUserIdAndIsReadFalse(userId)
			: notificationRepository.countByUserIdAndIsReadFalseAndTypeIn(userId, NotificationType.byTab(tab));
		return (int)count;
	}

	@Transactional
	public void markRead(Long userId, List<Long> ids) {
		// 중복 id가 있어도 자기 알림이면 정당한 요청이므로, 개수가 아니라 고유 id 집합으로 소유자 검사를 함
		Set<Long> distinctIds = new HashSet<>(ids);
		List<Notification> notifications = notificationRepository.findAllByIdInAndUserId(distinctIds, userId);
		if (notifications.size() != distinctIds.size()) {
			throw new BusinessException(NotificationErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("ids", ids);
		}
		notifications.forEach(Notification::markRead);
	}

	// marketingAgreed가 null이면 기존 값 유지. 값이 실제로 바뀔 때만 marketingAgreedAt이 갱신됨(User.updateNotificationSettings)
	@Transactional
	public NotificationSettings updateSettings(Long userId, boolean notifyResult, boolean notifyScrap,
		boolean notifyOperator, Boolean marketingAgreed) {
		User user = userRepository.findById(userId)
			.orElseThrow(() -> new BusinessException(UserErrorCode.NOT_FOUND).addContext("userId", userId));
		boolean resolvedMarketingAgreed = marketingAgreed == null ? user.isMarketingAgreed() : marketingAgreed;
		user.updateNotificationSettings(notifyResult, notifyScrap, notifyOperator, resolvedMarketingAgreed,
			LocalDateTime.now());
		return NotificationSettings.from(user);
	}

}
