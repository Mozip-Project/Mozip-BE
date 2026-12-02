package com.mozip.domain.message.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.interview.entity.Interview;
import com.mozip.domain.interview.entity.InterviewApplicant;
import com.mozip.domain.interview.entity.InterviewTimetableState;
import com.mozip.domain.interview.repository.InterviewApplicantRepository;
import com.mozip.domain.interview.repository.InterviewRepository;
import com.mozip.domain.interview.repository.InterviewTimetableStateRepository;
import com.mozip.domain.message.dto.EmailCheck;
import com.mozip.domain.message.dto.Recipient;
import com.mozip.domain.message.dto.ResultMessagePanel;
import com.mozip.domain.message.dto.ResultMessages;
import com.mozip.domain.message.entity.Message;
import com.mozip.domain.message.entity.MessageDelivery;
import com.mozip.domain.message.entity.MessageDeliveryStatus;
import com.mozip.domain.message.entity.MessageTarget;
import com.mozip.domain.message.entity.MessageType;
import com.mozip.domain.message.exception.MessageConflictReason;
import com.mozip.domain.message.exception.MessageErrorCode;
import com.mozip.domain.message.exception.MessageInputReason;
import com.mozip.domain.message.exception.MessageSendReason;
import com.mozip.domain.message.repository.MessageDeliveryRepository;
import com.mozip.domain.message.repository.MessageRepository;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.Position;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingStatus;
import com.mozip.domain.posting.exception.PostingErrorCode;
import com.mozip.domain.posting.repository.PositionRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.school.entity.School;
import com.mozip.domain.school.repository.SchoolRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;

// 서류 결과와 최종 결과 안내 메시지의 조회, 초안 저장, 발송 시작. 실제 메일 발송과 SENT 전환은 worker 몫
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MessageService {

	private static final List<MessageTarget> RESULT_TARGETS = List.of(MessageTarget.PASS, MessageTarget.FAIL);

	private final MessageRepository messageRepository;
	private final MessageDeliveryRepository messageDeliveryRepository;
	private final PostingRepository postingRepository;
	private final ApplicationRepository applicationRepository;
	private final PositionRepository positionRepository;
	private final UserRepository userRepository;
	private final SchoolRepository schoolRepository;
	private final InterviewRepository interviewRepository;
	private final InterviewApplicantRepository interviewApplicantRepository;
	private final InterviewTimetableStateRepository interviewTimetableStateRepository;
	private final OrganizationAccessChecker organizationAccessChecker;
	private final MessageNotifier messageNotifier;
	private final MessageMailQueue messageMailQueue;
	private final EntityManager entityManager;

	public ResultMessages getResultMessages(Long userId, Long postingId, MessageType type) {
		Posting posting = findPostingForOperator(userId, postingId);
		requireSupportedType(type);
		requireResultConfirmed(posting, type);
		return buildResultMessages(posting, type, findCandidates(posting, type));
	}

	@Transactional
	public Message save(Long userId, Long postingId, MessageType type, MessageTarget target, String subject,
		String body) {
		Posting posting = findPostingForOperator(userId, postingId);
		requireSupportedType(type);
		requireResultTarget(target);
		validateContent(subject, body);
		requireResultConfirmed(posting, type);

		User sender = userRepository.getReferenceById(userId);
		Message existing = messageRepository.findForUpdate(posting, type, target).orElse(null);
		if (existing == null) {
			return createDraft(posting, sender, type, target, subject, body);
		}
		if (!existing.isDraft()) {
			throw alreadySent(existing);
		}
		existing.updateDraft(sender, subject, body);
		return existing;
	}

	@Transactional
	public ResultMessages send(Long userId, Long postingId, MessageType type, List<MessageTarget> targets) {
		Posting posting = findPostingForOperator(userId, postingId);
		requireSupportedType(type);
		validateTargets(targets);
		requireResultConfirmed(posting, type);

		Map<MessageTarget, Message> messages = findMessages(posting, type);
		Map<MessageTarget, List<Candidate>> candidates = findCandidates(posting, type);
		// 대상 전부를 먼저 검사함. 한 대상이라도 조건을 못 채우면 아무 것도 바꾸지 않고 끝냄
		for (MessageTarget target : targets) {
			requireSendable(posting, target, messages.get(target), candidates.get(target));
		}
		if (targets.contains(MessageTarget.PASS) && needsInterviewInfo(posting, type)) {
			requireInterviewInfoReady(posting);
		}

		User sender = userRepository.getReferenceById(userId);
		for (MessageTarget target : targets) {
			Message message = messages.get(target);
			// 조건부 UPDATE가 0건이면 다른 요청이 먼저 발송을 시작한 것. 예외로 앞 대상의 전환까지 롤백됨
			if (messageRepository.startSending(message.getId(), sender, LocalDateTime.now()) == 0) {
				throw alreadySent(message);
			}
			// JPQL UPDATE는 이미 읽어 둔 엔티티를 바꾸지 않아서 DB 값으로 다시 맞춤
			entityManager.refresh(message);

			List<Candidate> sendable = candidates.get(target).stream().filter(Candidate::sendable).toList();
			List<MessageDelivery> deliveries = messageDeliveryRepository.saveAll(sendable.stream()
				.map(candidate -> MessageDelivery.create(message, candidate.application(), candidate.email()))
				.toList());
			// MOZIP 알림은 메일과 달리 이메일 경고가 있어도 받을 수 있어 전원(sendNotice와 같은 기준, #192/#201)
			messageNotifier.notifyResult(message,
				candidates.get(target).stream().map(Candidate::application).toList());
			messageMailQueue.enqueue(message, deliveries);
		}
		return buildResultMessages(posting, type, candidates);
	}

	// 공지 발송. 초안 저장 UI가 없어 이 호출 하나로 Message(SENDING)를 만들고 바로 발송을 시작함.
	// 같은 공고에 여러 번 보낼 수 있음(ALREADY_SENT 없음). 이메일 경고가 있는 지원자는 메일에서만 빠지고 알림은 전원에게 보냄.
	// 연락처 이메일은 선택 입력이라 전원이 경고여도 막지 않고 알림만 보냄(#192)
	@Transactional
	public Message sendNotice(Long userId, Long postingId, MessageTarget recipientType, String subject,
		String body) {
		Posting posting = findPostingForOperator(userId, postingId);
		if (posting.isDraft()) {
			throw new BusinessException(MessageErrorCode.CONFLICT, MessageConflictReason.POSTING_NOT_PUBLISHED)
				.addContext("postingId", posting.getId());
		}
		validateContent(subject, body);

		List<Candidate> candidates = findNoticeCandidates(posting, recipientType);
		if (candidates.isEmpty()) {
			throw notSendable(MessageSendReason.NO_RECIPIENTS, posting, recipientType);
		}
		List<Candidate> sendable = candidates.stream().filter(Candidate::sendable).toList();

		User sender = userRepository.getReferenceById(userId);
		Message message = messageRepository.saveAndFlush(
			Message.createNoticeSending(posting, sender, recipientType, subject, body));
		messageNotifier.notifyNotice(message, candidates.stream().map(Candidate::application).toList());
		// 메일 전달이 0건이면 worker가 처리할 일이 없어 SENDING에 머무르므로 바로 SENT로 끝냄
		if (sendable.isEmpty()) {
			message.markSent(LocalDateTime.now());
			return message;
		}
		List<MessageDelivery> deliveries = messageDeliveryRepository.saveAll(sendable.stream()
			.map(candidate -> MessageDelivery.create(message, candidate.application(), candidate.email()))
			.toList());
		messageMailQueue.enqueue(message, deliveries);
		return message;
	}

	// 같은 (공고, type, target)의 첫 저장이 동시에 들어오면 uk_messages_posting_id_type_target을 어김.
	// 그 트랜잭션은 더 쓸 수 없어 500 대신 다시 요청하면 되는 409로 바꿔서 던짐
	private Message createDraft(Posting posting, User sender, MessageType type, MessageTarget target, String subject,
		String body) {
		try {
			return messageRepository.saveAndFlush(Message.create(posting, sender, type, target, subject, body));
		} catch (DataIntegrityViolationException e) {
			throw new BusinessException(MessageErrorCode.CONFLICT, MessageConflictReason.CONCURRENT_SAVE)
				.addContext("postingId", posting.getId())
				.addContext("type", type)
				.addContext("target", target);
		}
	}

	private ResultMessages buildResultMessages(Posting posting, MessageType type,
		Map<MessageTarget, List<Candidate>> candidates) {
		Map<MessageTarget, Message> messages = findMessages(posting, type);
		Map<Long, Map<Long, MessageDelivery>> deliveries = messageDeliveryRepository
			.findAllByMessageInOrderById(messages.values())
			.stream()
			.collect(Collectors.groupingBy(delivery -> delivery.getMessage().getId(),
				Collectors.toMap(delivery -> delivery.getApplication().getId(), Function.identity())));
		Map<Long, Interview> interviewByApplicationId = needsInterviewInfo(posting, type)
			? findInterviewByApplicationId(posting) : Map.of();
		Map<MessageTarget, ResultMessagePanel> panels = new EnumMap<>(MessageTarget.class);
		for (MessageTarget target : RESULT_TARGETS) {
			Message message = messages.get(target);
			Map<Long, MessageDelivery> deliveryByApplicationId = message == null ? Map.of()
				: deliveries.getOrDefault(message.getId(), Map.of());
			// 면접 정보는 합격자 안내에만 씀
			Map<Long, Interview> interviews = target == MessageTarget.PASS ? interviewByApplicationId : Map.of();
			panels.put(target, buildPanel(posting, type, target, message, candidates.get(target),
				deliveryByApplicationId, interviews));
		}
		return new ResultMessages(posting, panels.get(MessageTarget.PASS), panels.get(MessageTarget.FAIL));
	}

	private ResultMessagePanel buildPanel(Posting posting, MessageType type, MessageTarget target, Message message,
		List<Candidate> candidates, Map<Long, MessageDelivery> deliveryByApplicationId,
		Map<Long, Interview> interviewByApplicationId) {
		List<Recipient> recipients = candidates.stream()
			.map(candidate -> {
				Long applicationId = candidate.application().getId();
				return new Recipient(candidate.application(), candidate.email(), candidate.check().warning(),
					candidate.check().suggestedDomain(), deliveryByApplicationId.get(applicationId),
					interviewByApplicationId.get(applicationId));
			})
			.toList();
		int delivered = countByStatus(deliveryByApplicationId, MessageDeliveryStatus.SUCCESS);
		int failed = countByStatus(deliveryByApplicationId, MessageDeliveryStatus.FAILED);
		return new ResultMessagePanel(target, message,
			ResultMessageTemplates.of(type, target, posting.getOrganization().getName(), posting.isHasInterview()),
			candidates.size(), (int)candidates.stream().filter(Candidate::sendable).count(),
			delivered + failed, delivered, failed, recipients);
	}

	private static int countByStatus(Map<Long, MessageDelivery> deliveries, MessageDeliveryStatus status) {
		return (int)deliveries.values().stream().filter(delivery -> delivery.getStatus() == status).count();
	}

	private Map<MessageTarget, Message> findMessages(Posting posting, MessageType type) {
		return messageRepository.findAllByPostingAndType(posting, type).stream()
			.collect(Collectors.toMap(Message::getTarget, Function.identity()));
	}

	// 공지 받는 사람. ALL은 제출된 지원서 전원, PASS/FAIL은 공고 단계에 맞는 결과(서류 또는 최종)가 그 값인 지원자만.
	// 결과가 아직 없는 단계(RECRUITING, DOC_REVIEW)에서 PASS/FAIL을 부르면 전원 제외돼 0명이 됨(NO_RECIPIENTS)
	private List<Candidate> findNoticeCandidates(Posting posting, MessageTarget recipientType) {
		List<Application> applications = applicationRepository
			.findAllByPostingAndStatus(posting, ApplicationStatus.SUBMITTED)
			.stream()
			.filter(application -> matchesRecipientType(posting.getStatus(), recipientType, application))
			.toList();
		userRepository.findAllById(applications.stream().map(a -> a.getUser().getId()).distinct().toList());

		// 같은 지원자가 같은 공고의 다른 포지션에 지원서를 여러 장 냈어도 공지는 한 통만 보냄(#168).
		// 대표 지원서는 id가 가장 작은 것으로 고정해 항상 같은 지원서가 뽑히게 함
		List<Application> distinctByUser = applications.stream()
			.collect(Collectors.toMap(application -> application.getUser().getId(), Function.identity(),
				(a1, a2) -> a1.getId() < a2.getId() ? a1 : a2))
			.values().stream().toList();

		EmailWarningChecker checker = new EmailWarningChecker(
			schoolRepository.findAll().stream().map(School::getEmailDomain).toList());
		return distinctByUser.stream()
			.sorted(Comparator.comparing((Application a) -> a.getUser().getName()).thenComparing(Application::getId))
			.map(application -> {
				String email = normalizeEmail(application.getUser().getContactEmail());
				return new Candidate(application, email, checker.check(email));
			})
			.toList();
	}

	// 공고가 FINAL_RESULT 단계 이후면 최종 결과, 그 전이면 서류 결과를 기준으로 고름
	private static boolean matchesRecipientType(PostingStatus postingStatus, MessageTarget recipientType,
		Application application) {
		if (recipientType == MessageTarget.ALL) {
			return true;
		}
		MessageTarget resultTarget = postingStatus == PostingStatus.FINAL_RESULT || postingStatus == PostingStatus.ENDED
			? finalResultTarget(application)
			: docResultTarget(application);
		return resultTarget == recipientType;
	}

	// 받는 사람 = 제출된 지원서 중 서류 결과(DOC_RESULT) 또는 최종 결과(FINAL_RESULT)가 PASS나 FAIL인 지원자.
	// 최종 결과는 서류 합격자에게만 정하므로 서류 불합격자는 최종 결과 안내를 받지 않음.
	// 지원자용 리졸버는 결과 발표 전까지 값을 가리지만 운영진 화면이라 엔티티의 실제 값을 씀. 이름순, 동명이인은 지원서 id순
	private Map<MessageTarget, List<Candidate>> findCandidates(Posting posting, MessageType type) {
		List<Application> applications = applicationRepository
			.findAllByPostingAndStatus(posting, ApplicationStatus.SUBMITTED)
			.stream()
			.filter(application -> targetOf(type, application) != null)
			.toList();
		// 지원자와 포지션을 한 번에 읽어 둠. 행마다 지연 로딩 쿼리가 나가지 않게 하려는 것
		userRepository.findAllById(applications.stream().map(a -> a.getUser().getId()).distinct().toList());
		positionRepository.findAllById(applications.stream()
			.map(Application::getPosition)
			.filter(Objects::nonNull)
			.map(Position::getId)
			.distinct()
			.toList());

		EmailWarningChecker checker = new EmailWarningChecker(
			schoolRepository.findAll().stream().map(School::getEmailDomain).toList());
		Map<MessageTarget, List<Candidate>> candidates = new EnumMap<>(MessageTarget.class);
		RESULT_TARGETS.forEach(target -> candidates.put(target, new ArrayList<>()));
		applications.stream()
			.sorted(Comparator.comparing((Application a) -> a.getUser().getName()).thenComparing(Application::getId))
			.forEach(application -> {
				String email = normalizeEmail(application.getUser().getContactEmail());
				candidates.get(targetOf(type, application))
					.add(new Candidate(application, email, checker.check(email)));
			});
		return candidates;
	}

	private static MessageTarget targetOf(MessageType type, Application application) {
		return type == MessageType.FINAL_RESULT ? finalResultTarget(application) : docResultTarget(application);
	}

	private static MessageTarget docResultTarget(Application application) {
		return switch (application.getDocResult()) {
			case PASS -> MessageTarget.PASS;
			case FAIL -> MessageTarget.FAIL;
			default -> null;
		};
	}

	// 최종 결과는 서류 합격자에게만 정하므로 서류 불합격자는 항상 null(제외)
	private static MessageTarget finalResultTarget(Application application) {
		if (application.getDocResult() != DocResult.PASS) {
			return null;
		}
		return switch (application.getFinalResult()) {
			case PASS -> MessageTarget.PASS;
			case FAIL -> MessageTarget.FAIL;
			case PENDING -> null;
		};
	}

	// 앞뒤 공백을 떼고 빈 값은 주소 없음(null)으로 봄
	private static String normalizeEmail(String contactEmail) {
		if (contactEmail == null || contactEmail.isBlank()) {
			return null;
		}
		return contactEmail.trim();
	}

	private void requireSendable(Posting posting, MessageTarget target, Message message, List<Candidate> candidates) {
		if (message == null) {
			throw notSendable(MessageSendReason.MESSAGE_NOT_SAVED, posting, target);
		}
		if (!message.isDraft()) {
			throw alreadySent(message);
		}
		if (message.getSubject().isBlank() || message.getBody().isBlank()) {
			throw notSendable(MessageSendReason.EMPTY_MESSAGE, posting, target);
		}
		if (candidates.isEmpty()) {
			throw notSendable(MessageSendReason.NO_RECIPIENTS, posting, target);
		}
		if (candidates.stream().noneMatch(Candidate::sendable)) {
			throw notSendable(MessageSendReason.NO_SENDABLE_RECIPIENTS, posting, target);
		}
	}

	// 면접 공고의 서류 결과 안내만 면접 일시와 장소를 씀
	private static boolean needsInterviewInfo(Posting posting, MessageType type) {
		return type == MessageType.DOC_RESULT && posting.isHasInterview();
	}

	// 지원서 id별 배정된 면접 칸. 한 공고에서 지원서는 한 칸에만 배정됨
	private Map<Long, Interview> findInterviewByApplicationId(Posting posting) {
		return interviewApplicantRepository.findAllWithInterviewByPosting(posting).stream()
			.collect(Collectors.toMap(assignment -> assignment.getApplication().getId(),
				InterviewApplicant::getInterview, (first, second) -> first));
	}

	// 합격 안내에 면접 일시와 장소가 들어가므로 타임테이블이 확정돼 있고 수정 중이 아니며 장소가 모두 채워져 있어야 함
	private void requireInterviewInfoReady(Posting posting) {
		if (posting.getTimetableConfirmedAt() == null) {
			throw notSendable(MessageSendReason.TIMETABLE_NOT_CONFIRMED, posting, MessageTarget.PASS);
		}
		boolean editing = interviewTimetableStateRepository.findByPosting(posting)
			.map(InterviewTimetableState::isEditing)
			.orElse(false);
		if (editing) {
			throw notSendable(MessageSendReason.TIMETABLE_EDITING, posting, MessageTarget.PASS);
		}
		List<Long> missingLocationIds = interviewRepository.findAllByPostingOrderByStartAtAscTrackAscIdAsc(posting)
			.stream()
			.filter(interview -> interview.getLocation() == null || interview.getLocation().isBlank())
			.map(Interview::getId)
			.toList();
		if (!missingLocationIds.isEmpty()) {
			throw notSendable(MessageSendReason.INTERVIEW_LOCATION_MISSING, posting, MessageTarget.PASS)
				.addContext("interviewIds", missingLocationIds);
		}
	}

	private static BusinessException notSendable(MessageSendReason reason, Posting posting, MessageTarget target) {
		return new BusinessException(MessageErrorCode.NOT_SENDABLE, reason)
			.addContext("postingId", posting.getId())
			.addContext("target", target);
	}

	private static BusinessException alreadySent(Message message) {
		return new BusinessException(MessageErrorCode.CONFLICT, MessageConflictReason.ALREADY_SENT)
			.addContext("messageId", message.getId());
	}

	// 없으면 POSTING_404, 그 공고 단체의 운영진이 아니면 COMMON_403
	private Posting findPostingForOperator(Long userId, Long postingId) {
		Posting posting = postingRepository.findByIdWithOrganization(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		Long organizationId = posting.getOrganization().getId();
		if (!organizationAccessChecker.isOperatorOf(userId, organizationId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("organizationId", organizationId);
		}
		return posting;
	}

	// 면접 안내와 공지는 화면이 정해진 뒤에 엶
	private static void requireSupportedType(MessageType type) {
		if (type != MessageType.DOC_RESULT && type != MessageType.FINAL_RESULT) {
			throw invalidInput(MessageInputReason.UNSUPPORTED_TYPE).addContext("type", type);
		}
	}

	private static void requireResultTarget(MessageTarget target) {
		if (!RESULT_TARGETS.contains(target)) {
			throw invalidInput(MessageInputReason.INVALID_TARGET).addContext("target", target);
		}
	}

	private static void validateTargets(List<MessageTarget> targets) {
		if (targets == null || targets.isEmpty()) {
			throw invalidInput(MessageInputReason.TARGETS_REQUIRED);
		}
		if (new HashSet<>(targets).size() != targets.size()) {
			throw invalidInput(MessageInputReason.DUPLICATE_TARGET).addContext("targets", targets);
		}
		targets.forEach(MessageService::requireResultTarget);
	}

	private static void validateContent(String subject, String body) {
		if (subject == null || subject.isBlank()) {
			throw invalidInput(MessageInputReason.SUBJECT_REQUIRED);
		}
		if (subject.length() > Message.SUBJECT_MAX_LENGTH) {
			throw invalidInput(MessageInputReason.SUBJECT_TOO_LONG).addContext("length", subject.length());
		}
		if (body == null || body.isBlank()) {
			throw invalidInput(MessageInputReason.BODY_REQUIRED);
		}
		if (body.length() > Message.BODY_MAX_LENGTH) {
			throw invalidInput(MessageInputReason.BODY_TOO_LONG).addContext("length", body.length());
		}
	}

	private static BusinessException invalidInput(MessageInputReason reason) {
		return new BusinessException(CommonErrorCode.INVALID_INPUT, reason);
	}

	// 서류 결과 안내는 서류 결과 확정 뒤에, 최종 결과 안내는 최종 결과 확정 뒤에 씀
	private static void requireResultConfirmed(Posting posting, MessageType type) {
		boolean confirmed = type == MessageType.FINAL_RESULT ? posting.isFinalResultConfirmed()
			: posting.isDocResultConfirmed();
		if (!confirmed) {
			throw new BusinessException(MessageErrorCode.CONFLICT, MessageConflictReason.RESULT_NOT_CONFIRMED)
				.addContext("postingId", posting.getId())
				.addContext("type", type);
		}
	}

	// 받는 사람 후보 한 명과 그 주소의 이메일 경고 판정
	private record Candidate(Application application, String email, EmailCheck check) {

		boolean sendable() {
			return check.sendable();
		}

	}

}
