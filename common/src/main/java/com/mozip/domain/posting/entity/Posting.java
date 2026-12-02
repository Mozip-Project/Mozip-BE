package com.mozip.domain.posting.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;

import com.mozip.domain.organization.entity.Organization;
import com.mozip.global.common.BaseEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 모집 공고
@Getter
@Entity
@Table(name = "postings")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Posting extends BaseEntity {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "organization_id", nullable = false)
	private Organization organization;

	// 이전 기수 불러오기로 만든 공고의 원본
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "source_posting_id")
	private Posting sourcePosting;

	@Column(nullable = false, length = 100)
	private String title;

	// 모집 학기 (예: 2026-2)
	@Column(length = 20)
	private String semester;

	// 모집 안내 (HTML)
	@Column(columnDefinition = "TEXT")
	private String content;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private PostingStatus status;

	// 작성 중 단계 1~4. DRAFT가 아니면 더 안 바뀜
	private Integer draftStep;

	@Column(nullable = false)
	private boolean hasInterview;

	@Column(nullable = false)
	private boolean noPosition;

	// null = 비공개
	@Column(length = 100)
	private String region;

	// null = 비공개
	@Column(length = 50)
	private String fee;

	@Column(nullable = false)
	private boolean allowEnrolled;

	@Column(nullable = false)
	private boolean allowOnLeave;

	// 지원자 프로필 사진 필수 여부. true면 제출 시 지원서에 프로필 사진이 없으면 막음(ApplicationService)
	@Column(nullable = false)
	private boolean profilePhotoRequired;

	// 지원 자격 직접 입력 (예: 1~3학년, 졸업 예정자 가능)
	@Column(length = 200)
	private String eligibilityNote;

	private LocalDate activityStartedOn;

	private LocalDate activityEndedOn;

	private LocalDateTime publishedAt;

	// 지원 접수 시작, 게시 후 이 시각 전까지는 공고만 보이고 지원 불가
	private LocalDateTime recruitStartAt;

	private LocalDateTime recruitEndAt;

	// 단계가 실제로 넘어간 시각(advanceStatus가 채움). 지원자에게 미리 보여줄 예정일은 docResultScheduledAt/
	// finalResultScheduledAt이 따로 있음
	private LocalDateTime docResultAt;

	private LocalDateTime finalResultAt;

	// 공고 작성자가 입력하는 발표 예정일(안내용). 실제 단계 전환은 이 값과 무관하게 advanceStatus로 따로 함
	private LocalDateTime docResultScheduledAt;

	private LocalDateTime finalResultScheduledAt;

	// 서류 결과를 확정한 시각, null = 미확정. PostingRepository.confirmDocResult(조건부 UPDATE)가 채움
	private LocalDateTime docResultConfirmedAt;

	// 최종 결과를 확정한 시각, null = 미확정. PostingRepository.confirmFinalResult(조건부 UPDATE)가 채움
	private LocalDateTime finalResultConfirmedAt;

	private Integer interviewMinutes;

	private Integer breakMinutes;

	@Enumerated(EnumType.STRING)
	@Column(length = 30)
	private AssignRule assignRule;

	private Integer maxApplicantsPerInterview;

	private Integer maxParallelInterviews;

	// 서류 평가에 문항별 점수(1~5점) 사용. 4단계 전에는 null
	private Boolean docScorePerQuestion;

	// 면접 평가에 질문별 점수 사용
	private Boolean interviewScorePerQuestion;

	// 지원자에게 보여줄 면접 안내 (준비물 등)
	@Column(columnDefinition = "TEXT")
	private String interviewGuide;

	// TODO(B 면접): 타임테이블 확정 메서드가 생기면 그쪽에서 채움. 지금은 컬럼만 둠
	private LocalDateTime timetableConfirmedAt;

	@Column(nullable = false)
	private int viewCount;

	// 최신순 정렬 기준 (게시, UP 시 갱신)
	private LocalDateTime bumpedAt;

	private Posting(Organization organization, String title) {
		this.organization = organization;
		this.title = title;
		this.status = PostingStatus.DRAFT;
		this.draftStep = 1;
		this.hasInterview = false;
		this.noPosition = false;
		this.allowEnrolled = true;
		this.allowOnLeave = false;
		this.profilePhotoRequired = false;
		this.viewCount = 0;
	}

	public static Posting create(Organization organization, String title) {
		return new Posting(organization, title);
	}

	// 1단계: 기본 정보
	public void updateBasicStep(String title, String content, String semester, String region, String fee,
		boolean allowEnrolled, boolean allowOnLeave, String eligibilityNote, LocalDate activityStartedOn,
		LocalDate activityEndedOn, LocalDateTime recruitStartAt, LocalDateTime recruitEndAt) {
		this.title = title;
		this.content = content;
		this.semester = semester;
		this.region = region;
		this.fee = fee;
		this.allowEnrolled = allowEnrolled;
		this.allowOnLeave = allowOnLeave;
		this.eligibilityNote = eligibilityNote;
		this.activityStartedOn = activityStartedOn;
		this.activityEndedOn = activityEndedOn;
		this.recruitStartAt = recruitStartAt;
		this.recruitEndAt = recruitEndAt;
		advanceDraftStep(1);
	}

	// 1단계: 지원자 프로필 사진 필수 여부. updateBasicStep과 별도 메서드로 둬서 이 필드만 바꾸는 호출(테스트 등)이
	// 나머지 1단계 필드를 다시 채워 넣지 않아도 되게 함
	public void changeProfilePhotoRequired(boolean profilePhotoRequired) {
		this.profilePhotoRequired = profilePhotoRequired;
	}

	// 1단계: 발표 예정일. updateBasicStep과 별도 메서드로 둬서 이 필드만 바꾸는 호출이 나머지 1단계 필드를
	// 다시 채워 넣지 않아도 되게 함(changeProfilePhotoRequired와 같은 이유)
	public void changeResultSchedule(LocalDateTime docResultScheduledAt, LocalDateTime finalResultScheduledAt) {
		this.docResultScheduledAt = docResultScheduledAt;
		this.finalResultScheduledAt = finalResultScheduledAt;
	}

	// 2단계: 포지션 (Position 목록 자체는 리포지토리에서 통째로 교체)
	public void updatePositionsStep(boolean noPosition) {
		this.noPosition = noPosition;
		advanceDraftStep(2);
	}

	// 3단계: 면접 (InterviewTimeRange 목록은 리포지토리에서 통째로 교체)
	public void updateInterviewStep(boolean hasInterview, Integer interviewMinutes,
		Integer breakMinutes, AssignRule assignRule, Integer maxApplicantsPerInterview,
		Integer maxParallelInterviews) {
		this.hasInterview = hasInterview;
		this.interviewMinutes = hasInterview ? interviewMinutes : null;
		this.breakMinutes = hasInterview ? breakMinutes : null;
		this.assignRule = hasInterview ? assignRule : null;
		this.maxApplicantsPerInterview = hasInterview ? maxApplicantsPerInterview : null;
		this.maxParallelInterviews = hasInterview ? maxParallelInterviews : null;
		advanceDraftStep(3);
	}

	// 4단계: 문항 (Question 목록은 리포지토리에서 통째로 교체)
	public void updateQuestionsStep(boolean docScorePerQuestion) {
		this.docScorePerQuestion = docScorePerQuestion;
		advanceDraftStep(4);
	}

	// 면접 질문 저장 때 같이 정함 (InterviewQuestion 목록은 리포지토리에서 통째로 교체). 작성 단계는 건드리지 않음
	public void changeInterviewScorePerQuestion(boolean interviewScorePerQuestion) {
		this.interviewScorePerQuestion = interviewScorePerQuestion;
	}

	// publishedAt/bumpedAt은 LocalDateTimeScalar가 서울 시각으로 저장한 recruitStartAt/recruitEndAt과 비교되므로,
	// now도 호출하는 쪽(PostingService)에서 서울 시각 기준으로 넘겨받음 (closingSoon과 같은 이유)
	public void publishNow(LocalDateTime now) {
		this.status = PostingStatus.RECRUITING;
		this.publishedAt = now;
		this.bumpedAt = now;
	}

	public boolean isDraft() {
		return status == PostingStatus.DRAFT;
	}

	public boolean isEnded() {
		return status == PostingStatus.ENDED;
	}

	public boolean isDocResultConfirmed() {
		return docResultConfirmedAt != null;
	}

	public boolean isFinalResultConfirmed() {
		return finalResultConfirmedAt != null;
	}

	// advancePostingStatus에서 씀. DOC_RESULT_NOT_CONFIRMED 등 서비스 레벨 조건은 호출하는 쪽(PostingService)에서 끝내고 넘어옴.
	// 상태 전이 자체는 여기서 막아서, PostingService를 거치지 않고 공유 엔티티를 직접 다루는 호출(예: B 도메인)도 잘못된 전이를 할 수 없게 함
	// 스케줄러의 자동 전환은 조건부 UPDATE(PostingRepository)로 따로 처리해 이 메서드를 안 탐
	public void advanceStatus(PostingStatus to, LocalDateTime now) {
		if (!canAdvanceTo(to)) {
			throw new IllegalArgumentException("허용되지 않는 전환: " + status + " -> " + to);
		}
		this.status = to;
		if (to == PostingStatus.DOC_RESULT_NOTICE) {
			this.docResultAt = now;
		} else if (to == PostingStatus.FINAL_RESULT) {
			this.finalResultAt = now;
		}
	}

	// 다음 단계로 가는 전이이거나, 임시저장으로 되돌리는 DRAFT 복귀면 허용
	public boolean canAdvanceTo(PostingStatus to) {
		return to != null && (to == PostingStatus.DRAFT || to == nextStatus());
	}

	// 허용하는 단 하나의 다음 단계. 없으면(DRAFT, ENDED) null
	private PostingStatus nextStatus() {
		return switch (status) {
			case RECRUITING -> PostingStatus.DOC_REVIEW;
			case DOC_REVIEW -> PostingStatus.DOC_RESULT_NOTICE;
			case DOC_RESULT_NOTICE -> hasInterview ? PostingStatus.INTERVIEW : PostingStatus.FINAL_RESULT;
			case INTERVIEW -> PostingStatus.FINAL_RESULT;
			case FINAL_RESULT -> PostingStatus.ENDED;
			case DRAFT, ENDED -> null;
		};
	}

	private void advanceDraftStep(int step) {
		if (draftStep == null || draftStep < step) {
			this.draftStep = step;
		}
	}

}
