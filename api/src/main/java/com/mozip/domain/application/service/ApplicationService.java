package com.mozip.domain.application.service;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.application.dto.AnswerInput;
import com.mozip.domain.application.dto.ApplicationInput;
import com.mozip.domain.application.dto.AttachmentInput;
import com.mozip.domain.application.dto.MyApplicationTab;
import com.mozip.domain.application.dto.MyApplicationTabCounts;
import com.mozip.domain.application.dto.MyApplications;
import com.mozip.domain.application.entity.Answer;
import com.mozip.domain.application.entity.Application;
import com.mozip.domain.application.entity.ApplicationStatus;
import com.mozip.domain.application.entity.Attachment;
import com.mozip.domain.application.entity.AttachmentType;
import com.mozip.domain.application.entity.DocResult;
import com.mozip.domain.application.entity.FinalResult;
import com.mozip.domain.application.exception.ApplicationConflictReason;
import com.mozip.domain.application.exception.ApplicationErrorCode;
import com.mozip.domain.application.exception.ApplicationForbiddenReason;
import com.mozip.domain.application.exception.ApplicationInputReason;
import com.mozip.domain.application.repository.AnswerRepository;
import com.mozip.domain.application.repository.ApplicationRepository;
import com.mozip.domain.application.repository.AttachmentRepository;
import com.mozip.domain.file.dto.FilePurpose;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.interview.service.InterviewAvailabilityService;
import com.mozip.domain.organization.service.OrganizationAccessChecker;
import com.mozip.domain.posting.entity.FileType;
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
import com.mozip.domain.school.entity.SchoolVerification;
import com.mozip.domain.school.entity.SchoolVerificationMethod;
import com.mozip.domain.school.repository.SchoolVerificationRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.common.response.FieldErrorResponse;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

import lombok.RequiredArgsConstructor;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ApplicationService {

	private final ApplicationRepository applicationRepository;
	private final AnswerRepository answerRepository;
	private final AttachmentRepository attachmentRepository;
	private final PostingRepository postingRepository;
	private final PositionRepository positionRepository;
	private final QuestionRepository questionRepository;
	private final UserRepository userRepository;
	private final SchoolVerificationRepository schoolVerificationRepository;
	private final InterviewAvailabilityService interviewAvailabilityService;
	private final OrganizationAccessChecker organizationAccessChecker;
	private final FileService fileService;
	private final ObjectMapper objectMapper;
	private final Clock clock;

	@Transactional
	public Application saveDraft(Long userId, Long postingId, ApplicationInput input) {
		Posting posting = findPosting(postingId);
		requireRecruiting(posting);
		User user = findUser(userId);

		Position position = resolvePosition(posting, input.positionId());
		if (!posting.isNoPosition() && position == null) {
			throw new BusinessException(ApplicationErrorCode.INVALID_INPUT, ApplicationInputReason.POSITION_REQUIRED)
				.addContext("postingId", posting.getId());
		}

		// 같은 공고의 다른 포지션에는 별도 지원서로 지원할 수 있어, 지원서는 (공고, 포지션, 회원)으로 찾음
		Application application = findOrCreateDraft(posting, position, user);
		if (!application.isDraft()) {
			throw new BusinessException(ApplicationErrorCode.CONFLICT, ApplicationConflictReason.ALREADY_SUBMITTED)
				.addContext("applicationId", application.getId());
		}

		// 면접 없는 공고는 availableTimes를 받아도 저장하지 않음
		List<LocalDateTime> availableTimes = posting.isHasInterview() && input.availableTimes() != null
			? input.availableTimes() : List.of();
		String profileImageKey = resolveProfileImageKey(input.profileImageFileKey());
		application.updateDraft(position, availableTimes, input.department(), input.grade(), profileImageKey);
		replaceAnswers(application, posting, position, input.answers());

		// 열려 있는 블록인지는 B의 InterviewAvailabilityService가 확인하고 저장함
		if (posting.isHasInterview()) {
			interviewAvailabilityService.save(application.getId(), availableTimes);
		}
		return application;
	}

	// 동시에 같은 (posting, position, user)로 saveApplicationDraft가 들어오면 uk_applications_posting_position_user나
	// uk_applications_posting_user_no_position을 어겨 DataIntegrityViolationException이 날 수 있음.
	// 500 대신 재요청하면 되는 409로 바꿔서 던짐 (test.md)
	private Application findOrCreateDraft(Posting posting, Position position, User user) {
		Optional<Application> existing = position != null
			? applicationRepository.findByPostingAndPositionAndUser(posting, position, user)
			: applicationRepository.findByPostingAndPositionIsNullAndUser(posting, user);
		return existing.orElseGet(() -> {
			try {
				return applicationRepository.save(Application.create(posting, position, user));
			} catch (DataIntegrityViolationException e) {
				throw new BusinessException(ApplicationErrorCode.CONFLICT, ApplicationConflictReason.CONCURRENT_SAVE)
					.addContext("postingId", posting.getId())
					.addContext("userId", user.getId());
			}
		});
	}

	@Transactional
	public Application submit(Long userId, Long applicationId) {
		Application application = findById(applicationId);
		if (!application.isOwnedBy(userId)) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", userId)
				.addContext("applicationId", applicationId);
		}
		if (!application.isDraft()) {
			throw new BusinessException(ApplicationErrorCode.CONFLICT, ApplicationConflictReason.ALREADY_SUBMITTED)
				.addContext("applicationId", applicationId);
		}
		// 제출 도중에 공고가 다음 단계로 넘어가거나 서류 결과가 확정되지 않게 공고 행을 공유 잠금으로 읽음
		Long postingId = application.getPosting().getId();
		Posting posting = postingRepository.findByIdForShare(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
		requireRecruiting(posting);

		User user = application.getUser();
		if (!user.isSchoolVerified()) {
			throw new BusinessException(ApplicationErrorCode.FORBIDDEN, ApplicationForbiddenReason.SCHOOL_NOT_VERIFIED)
				.addContext("userId", userId);
		}

		validateAnswers(application, posting);

		application.submit(buildProfileSnapshot(user, application), LocalDateTime.now(clock));
		return application;
	}

	// 운영진은 제출 전(DRAFT) 지원서는 못 봄. 지원자가 제출 버튼을 누르기 전 내용까지 보이면 안 됨
	public Application findDetail(Long applicationId, Long requestUserId) {
		Application application = findById(applicationId);
		boolean isOwner = application.isOwnedBy(requestUserId);
		boolean isOperatorViewable = !application.isDraft() && isOperatorOfPosting(application, requestUserId);
		if (!isOwner && !isOperatorViewable) {
			throw new BusinessException(CommonErrorCode.FORBIDDEN)
				.addContext("userId", requestUserId)
				.addContext("applicationId", applicationId);
		}
		return application;
	}

	// posting을 join fetch로 다시 조회해서, 지연 로딩된 application.getPosting()의 organization에 안전하게 접근함
	private boolean isOperatorOfPosting(Application application, Long userId) {
		Posting posting = postingRepository.findByIdWithOrganization(application.getPosting().getId())
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND)
				.addContext("postingId", application.getPosting().getId()));
		return organizationAccessChecker.isOperatorOf(userId, posting.getOrganization().getId());
	}

	// 탈퇴로 철회된 지원서는 전부 빼고, 나머지를 작성 중/진행 중/종료 탭으로 나눠 목록과 탭별 개수를 돌려줌.
	// tab을 생략하면 전체 목록, 보내면 그 탭만. 개수(tabCounts)는 tab과 상관없이 항상 세 탭 모두
	public MyApplications findMyApplications(Long userId, MyApplicationTab tab) {
		User user = findUser(userId);
		List<Application> applications = applicationRepository.findAllByUserOrderByCreatedAtDesc(user).stream()
			.filter(application -> application.getWithdrawnAt() == null)
			.toList();
		Map<Long, PostingStatus> statusByPostingId = postingRepository.findAllById(
			applications.stream().map(application -> application.getPosting().getId()).distinct().toList())
			.stream()
			.collect(Collectors.toMap(Posting::getId, Posting::getStatus));
		Map<Application, MyApplicationTab> tabByApplication = applications.stream()
			.collect(Collectors.toMap(Function.identity(),
				application -> classifyTab(application, statusByPostingId.get(application.getPosting().getId()))));

		MyApplicationTabCounts tabCounts = new MyApplicationTabCounts(
			countTab(tabByApplication, MyApplicationTab.WRITING), countTab(tabByApplication, MyApplicationTab.IN_PROGRESS),
			countTab(tabByApplication, MyApplicationTab.ENDED));
		List<Application> filtered = tab == null ? applications
			: applications.stream().filter(application -> tabByApplication.get(application) == tab).toList();
		return new MyApplications(filtered, tabCounts);
	}

	// DRAFT면 작성 중. 제출됐으면 공고가 ENDED인지로 진행 중/종료를 가름(서류·최종 불합격이어도 공고가 끝날 때까지 진행 중, MVP 정책)
	private static MyApplicationTab classifyTab(Application application, PostingStatus postingStatus) {
		if (application.isDraft()) {
			return MyApplicationTab.WRITING;
		}
		return postingStatus == PostingStatus.ENDED ? MyApplicationTab.ENDED : MyApplicationTab.IN_PROGRESS;
	}

	private static int countTab(Map<Application, MyApplicationTab> tabByApplication, MyApplicationTab tab) {
		return (int)tabByApplication.values().stream().filter(value -> value == tab).count();
	}

	// B의 서류 평가 대상 조회용 연결 함수 (A -> B, ab-boundary.md)
	public List<Application> getSubmittedApplications(Long postingId) {
		Posting posting = findPosting(postingId);
		return applicationRepository.findAllByPostingAndStatus(posting, ApplicationStatus.SUBMITTED);
	}

	// 공고가 결과 발표 단계까지 가기 전에는 지원자에게 PENDING으로 가림
	public DocResult resolveDocResult(Application application, PostingStatus postingStatus) {
		return postingStatus != null && postingStatus.isDocResultVisible()
			? application.getDocResult()
			: DocResult.PENDING;
	}

	public FinalResult resolveFinalResult(Application application, PostingStatus postingStatus) {
		return postingStatus != null && postingStatus.isFinalResultVisible()
			? application.getFinalResult()
			: FinalResult.PENDING;
	}

	// 지원자 본인에게 면접 정보를 보여줄 조건. 발표 전, 서류 불합격, 타임테이블 확정 전이면 가림(배정 여부는 호출 쪽에서 따로 확인)
	public boolean isInterviewVisibleToOwner(Application application, Posting posting) {
		return posting.getStatus().isDocResultVisible() && application.getDocResult() == DocResult.PASS
			&& posting.getTimetableConfirmedAt() != null;
	}

	private void replaceAnswers(Application application, Posting posting, Position position,
		List<AnswerInput> answerInputs) {
		answerRepository.deleteAllByApplication(application);
		if (answerInputs == null || answerInputs.isEmpty()) {
			return;
		}
		// 답변마다 따로 조회하면 N+1이라, 문항을 한 번에 묶어서 가져옴
		List<Long> questionIds = answerInputs.stream().map(AnswerInput::questionId).distinct().toList();
		Map<Long, Question> questionById = questionRepository.findAllById(questionIds).stream()
			.collect(Collectors.toMap(Question::getId, Function.identity()));

		for (AnswerInput i : answerInputs) {
			Question question = questionById.get(i.questionId());
			if (question == null) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT)
					.addContext("questionId", i.questionId());
			}
			if (!question.getPosting().getId().equals(posting.getId())) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT, ApplicationInputReason.QUESTION_FROM_ANOTHER_POSTING)
					.addContext("questionId", i.questionId());
			}
			if (question.getPosition() != null
				&& (position == null || !question.getPosition().getId().equals(position.getId()))) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT, ApplicationInputReason.QUESTION_NOT_FOR_POSITION)
					.addContext("questionId", i.questionId());
			}
			validateAttachments(question, i.attachments());
			Answer answer = Answer.create(application, question, i.content());
			answerRepository.save(answer);
			if (i.attachments() != null) {
				for (AttachmentInput a : i.attachments()) {
					Integer size = a.type() == AttachmentType.FILE ? headObjectSizeOrThrow(a.url()) : null;
					attachmentRepository.save(Attachment.create(answer, a.type(), a.url(), a.fileName(), size));
				}
			}
		}
	}

	// 어노테이션으로 표현 못 하는, 타입에 따라 달라지는 검사. FILE_LINK가 아닌 문항에 첨부가 오면 막고,
	// LINK는 http(s) 주소만, FILE은 APPLICATION_ATTACHMENT 용도로 발급받은 fileKey만 허용
	private void validateAttachments(Question question, List<AttachmentInput> attachments) {
		if (attachments == null || attachments.isEmpty()) {
			return;
		}
		if (question.getType() != QuestionType.FILE_LINK) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT,
				ApplicationInputReason.ATTACHMENT_NOT_ALLOWED_FOR_QUESTION_TYPE)
				.addContext("questionId", question.getId());
		}
		for (AttachmentInput a : attachments) {
			boolean valid = a.type() == AttachmentType.LINK ? isHttpUrl(a.url()) : isAttachmentFileKey(a.url());
			if (!valid) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT, ApplicationInputReason.INVALID_ATTACHMENT_URL)
					.addContext("questionId", question.getId())
					.addContext("url", a.url());
			}
			if (!isAllowedByQuestionOptions(question, a)) {
				throw new BusinessException(CommonErrorCode.INVALID_INPUT, ApplicationInputReason.ATTACHMENT_TYPE_NOT_ALLOWED)
					.addContext("questionId", question.getId())
					.addContext("url", a.url());
			}
		}
	}

	// LINK는 문항이 acceptLink를 받을 때만, FILE은 acceptFile을 받고 fileKey 확장자가 문항의 fileTypes에 속할 때만 허용
	private boolean isAllowedByQuestionOptions(Question question, AttachmentInput attachment) {
		if (attachment.type() == AttachmentType.LINK) {
			return Boolean.TRUE.equals(question.getAcceptLink());
		}
		if (!Boolean.TRUE.equals(question.getAcceptFile())) {
			return false;
		}
		FileType fileType = FileType.fromExtension(attachment.url());
		return fileType != null && question.getFileTypes() != null
			&& question.getFileTypes().contains(fileType.name());
	}

	private boolean isHttpUrl(String url) {
		try {
			String scheme = URI.create(url).getScheme();
			return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	// 발급 당시 purpose와 다른 fileKey가 들어오는 것을 막음 (예: 다른 purpose로 발급받은 키 재사용)
	private boolean isAttachmentFileKey(String fileKey) {
		return fileKey.startsWith(FilePurpose.APPLICATION_ATTACHMENT.keyPrefix() + "/");
	}

	// null(프로필 사진 없음)은 그대로 허용. 값이 있으면 PROFILE_IMAGE 용도로 발급받은 fileKey인지 확인
	private String resolveProfileImageKey(String fileKey) {
		if (fileKey == null) {
			return null;
		}
		if (!fileKey.startsWith(FilePurpose.PROFILE_IMAGE.keyPrefix() + "/")) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("profileImageFileKey", fileKey);
		}
		return fileKey;
	}

	// 크기는 클라이언트가 신고한 값을 받지 않고 S3에 직접 물어봄. 업로드가 안 됐으면(NoSuchKey) 잘못된 첨부로 거절
	private Integer headObjectSizeOrThrow(String fileKey) {
		try {
			return Math.toIntExact(fileService.headObjectSize(fileKey));
		} catch (NoSuchKeyException e) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, ApplicationInputReason.INVALID_ATTACHMENT_URL)
				.addContext("url", fileKey);
		}
	}

	private void validateAnswers(Application application, Posting posting) {
		List<Question> questions = questionRepository.findAllByPostingOrderBySortOrder(posting);
		List<Answer> answers = answerRepository.findAllByApplicationOrderById(application);
		Map<Long, Answer> answerByQuestionId = new LinkedHashMap<>();
		for (Answer answer : answers) {
			answerByQuestionId.put(answer.getQuestion().getId(), answer);
		}
		// 문항마다 따로 조회하면 N+1이라, 답변들의 첨부를 한 번에 묶어서 가져와 답변 id별 개수로 센다
		Map<Long, Integer> attachmentCountByAnswerId = new LinkedHashMap<>();
		if (!answers.isEmpty()) {
			for (Attachment attachment : attachmentRepository.findAllByAnswerInOrderById(answers)) {
				attachmentCountByAnswerId.merge(attachment.getAnswer().getId(), 1, Integer::sum);
			}
		}

		Position position = application.getPosition();
		List<FieldErrorResponse> fieldErrors = new ArrayList<>();
		if (!posting.isNoPosition() && position == null) {
			fieldErrors.add(new FieldErrorResponse("position", "지원 포지션을 선택해주세요."));
		}
		for (Question question : questions) {
			if (question.getPosition() != null
				&& (position == null || !question.getPosition().getId().equals(position.getId()))) {
				continue;
			}
			Answer answer = answerByQuestionId.get(question.getId());
			int attachmentCount = answer == null ? 0 : attachmentCountByAnswerId.getOrDefault(answer.getId(), 0);
			validateAnswer(question, answer, attachmentCount, fieldErrors);
		}
		// 면접 공고인데 saveApplicationDraft에서 availableTimes를 한 번도 안 골랐으면 제출 시점에 막음
		if (posting.isHasInterview() && application.getAvailableTimes().isEmpty()) {
			fieldErrors.add(new FieldErrorResponse("availableTimes", "면접 가능 시간을 선택해주세요."));
		}
		if (posting.isProfilePhotoRequired() && application.getProfileImageKey() == null) {
			fieldErrors.add(new FieldErrorResponse("profileImage", "프로필 사진을 등록해주세요."));
		}
		if (!fieldErrors.isEmpty()) {
			throw new BusinessException(ApplicationErrorCode.INVALID_INPUT).withFieldErrors(fieldErrors);
		}
	}

	private void validateAnswer(Question question, Answer answer, int attachmentCount,
		List<FieldErrorResponse> fieldErrors) {
		String field = "question:" + question.getId();
		boolean blank = answer == null || answer.getContent() == null || answer.getContent().isBlank();

		if (question.isRequired() && question.getType() != QuestionType.FILE_LINK && blank) {
			fieldErrors.add(new FieldErrorResponse(field, "필수 문항입니다."));
			return;
		}
		if (question.isRequired() && question.getType() == QuestionType.FILE_LINK && attachmentCount == 0) {
			fieldErrors.add(new FieldErrorResponse(field, "필수 첨부입니다."));
			return;
		}
		if (answer == null) {
			return;
		}
		if (question.getType() == QuestionType.TEXT && question.getMaxLength() != null
			&& answer.getContent() != null && answer.getContent().length() > question.getMaxLength()) {
			fieldErrors.add(new FieldErrorResponse(field, "글자 수 제한을 넘었습니다."));
		}
		if (question.getType() == QuestionType.FILE_LINK && question.getMaxFiles() != null
			&& attachmentCount > question.getMaxFiles()) {
			fieldErrors.add(new FieldErrorResponse(field, "첨부 개수 제한을 넘었습니다."));
		}
		if (question.getType() == QuestionType.SINGLE_CHOICE && !blank
			&& !isValidChoice(question, answer.getContent())) {
			fieldErrors.add(new FieldErrorResponse(field, "선택지에 없는 값입니다."));
		}
		if (question.getType() == QuestionType.MULTI_CHOICE && !blank) {
			List<String> selected = readStringList(answer.getContent());
			if (selected == null || !selected.stream().allMatch(c -> isValidChoice(question, c))) {
				fieldErrors.add(new FieldErrorResponse(field, "선택지에 없는 값입니다."));
			} else if (selected.isEmpty() && question.isRequired()) {
				fieldErrors.add(new FieldErrorResponse(field, "필수 문항입니다."));
			}
		}
		if (question.getType() == QuestionType.TABLE && !blank) {
			List<List<String>> rows = readTable(answer.getContent());
			if (rows == null) {
				fieldErrors.add(new FieldErrorResponse(field, "표 형식이 올바르지 않습니다."));
			} else if (rows.isEmpty() && question.isRequired()) {
				fieldErrors.add(new FieldErrorResponse(field, "필수 문항입니다."));
			} else if (question.getMaxRows() != null && rows.size() > question.getMaxRows()) {
				fieldErrors.add(new FieldErrorResponse(field, "행 수 제한을 넘었습니다."));
			} else if (question.getColumns() != null
				&& rows.stream().anyMatch(row -> row.size() != question.getColumns().size())) {
				fieldErrors.add(new FieldErrorResponse(field, "열 구성이 문항과 다릅니다."));
			}
		}
	}

	private boolean isValidChoice(Question question, String choice) {
		return question.getChoices() != null && question.getChoices().contains(choice);
	}

	// 선택지는 문자열이어야 함. [1]처럼 다른 타입이 섞여 있으면 선택지 불일치로 처리 (원소를 String으로 바로 캐스팅하면 ClassCastException)
	private List<String> readStringList(String json) {
		List<?> raw;
		try {
			raw = objectMapper.readValue(json, List.class);
		} catch (RuntimeException e) {
			return null;
		}
		if (raw == null) {
			return null;
		}
		for (Object element : raw) {
			if (!(element instanceof String)) {
				return null;
			}
		}
		return (List<String>)raw;
	}

	private List<List<String>> readTable(String json) {
		try {
			return objectMapper.readValue(json, new TypeReference<List<List<String>>>() {
			});
		} catch (RuntimeException e) {
			return null;
		}
	}

	private Position resolvePosition(Posting posting, Long positionId) {
		if (positionId == null) {
			return null;
		}
		Position position = positionRepository.findById(positionId)
			.orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_INPUT)
				.addContext("positionId", positionId));
		if (!position.getPosting().getId().equals(posting.getId())) {
			throw new BusinessException(CommonErrorCode.INVALID_INPUT, ApplicationInputReason.POSITION_FROM_ANOTHER_POSTING)
				.addContext("positionId", positionId);
		}
		return position;
	}

	private void requireRecruiting(Posting posting) {
		// recruitStartAt/recruitEndAt은 LocalDateTimeScalar가 서울 시각으로 저장한 값이라, now도 서울 시각 기준으로 맞춤
		LocalDateTime now = LocalDateTime.now(clock);
		boolean withinWindow = (posting.getRecruitStartAt() == null || !now.isBefore(posting.getRecruitStartAt()))
			&& (posting.getRecruitEndAt() == null || !now.isAfter(posting.getRecruitEndAt()));
		if (posting.getStatus() != PostingStatus.RECRUITING || !withinWindow) {
			throw new BusinessException(PostingErrorCode.CONFLICT, PostingConflictReason.NOT_RECRUITING)
				.addContext("postingId", posting.getId());
		}
	}

	private String buildProfileSnapshot(User user, Application application) {
		Map<String, Object> snapshot = new LinkedHashMap<>();
		snapshot.put("name", user.getName());
		snapshot.put("phone", user.getPhone());
		snapshot.put("email", user.getContactEmail());
		snapshot.put("schoolEmail", resolveSchoolEmail(user));
		snapshot.put("school", user.getSchool() == null ? null : user.getSchool().getName());
		snapshot.put("department", application.getDepartment());
		snapshot.put("grade", application.getGrade() == null ? null : application.getGrade().name());
		snapshot.put("profileImageKey", application.getProfileImageKey());
		return objectMapper.writeValueAsString(snapshot);
	}

	// Me.schoolEmail과 같은 기준: 학교 메일 인증(SCHOOL_EMAIL, APPROVED)으로 인증한 가장 최근 메일. 없으면 null
	private String resolveSchoolEmail(User user) {
		return schoolVerificationRepository
			.findTopByUserAndMethodAndStatusOrderByCreatedAtDesc(user, SchoolVerificationMethod.SCHOOL_EMAIL,
				ReviewStatus.APPROVED)
			.map(SchoolVerification::getEmail)
			.orElse(null);
	}

	private Posting findPosting(Long postingId) {
		return postingRepository.findById(postingId)
			.orElseThrow(() -> new BusinessException(PostingErrorCode.NOT_FOUND).addContext("postingId", postingId));
	}

	private User findUser(Long userId) {
		return userRepository.findById(userId)
			.orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_INPUT).addContext("userId", userId));
	}

	private Application findById(Long applicationId) {
		return applicationRepository.findById(applicationId)
			.orElseThrow(() -> new BusinessException(ApplicationErrorCode.NOT_FOUND)
				.addContext("applicationId", applicationId));
	}

}
