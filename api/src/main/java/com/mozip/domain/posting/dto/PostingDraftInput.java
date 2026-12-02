package com.mozip.domain.posting.dto;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.graphql.data.ArgumentValue;

import com.mozip.domain.posting.entity.AssignRule;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

// 4단계 입력을 한 타입에 전부 모아두고, 단계별로 그 단계에 해당하는 필드만 채워서 보냄 (나머지는 null = 기존 값 유지)
// 단계별 부분 저장과 같이 쓰므로 null은 통과하는 @Size/@Positive만 쓰고 @NotBlank/@NotNull은 붙이지 않음
// semester/region/fee/eligibilityNote/activityStartedOn/activityEndedOn은 선택 항목이라 지울 수도 있어야 해서
// ArgumentValue로 받음 (필드를 안 보냄 = 기존 값 유지, null을 보냄 = 지움). ArgumentValue에는 Bean Validation이
// 안 걸려서(지원하는 ConstraintValidator가 없음) 길이 검사는 PostingService에서 직접 함
public record PostingDraftInput(
	// 1단계 basic
	@Size(max = 100, message = "제목은 100자까지 입력할 수 있어요") String title,
	String content,
	ArgumentValue<String> semester,
	ArgumentValue<String> region,
	ArgumentValue<String> fee,
	Boolean allowEnrolled,
	Boolean allowOnLeave,
	ArgumentValue<String> eligibilityNote,
	ArgumentValue<LocalDate> activityStartedOn,
	ArgumentValue<LocalDate> activityEndedOn,
	LocalDateTime recruitStartAt,
	LocalDateTime recruitEndAt,
	List<@Valid PostingImageInput> images,

	// 2단계 positions
	Boolean noPosition,
	List<@Valid PositionInput> positions,

	// 3단계 interview
	Boolean hasInterview,
	@Positive(message = "면접 시간은 1분 이상이어야 해요") Integer interviewMinutes,
	@PositiveOrZero(message = "휴식 시간은 0분 이상이어야 해요") Integer breakMinutes,
	AssignRule assignRule,
	@Positive(message = "면접당 최대 인원은 1명 이상이어야 해요") Integer maxApplicantsPerInterview,
	@Positive(message = "동시 진행 면접 수는 1개 이상이어야 해요") Integer maxParallelInterviews,
	List<@Valid InterviewTimeRangeInput> interviewTimeRanges,

	// 4단계 questions
	Boolean docScorePerQuestion,
	List<@Valid QuestionInput> questions,

	// 1단계 basic. 뒤에 붙인 이유는 이미 위치 인자로 호출하는 코드가 많아 끝에 추가해 영향을 줄이기 위함
	Boolean profilePhotoRequired,
	// 발표 예정일(안내용). null = 기존 값 유지 (recruitStartAt/recruitEndAt과 같은 방식, 지울 수는 없음).
	// profilePhotoRequired와 같은 이유로 끝에 붙임
	LocalDateTime docResultScheduledAt,
	LocalDateTime finalResultScheduledAt
) {

	// GraphQL 요청은 항상 omitted()/ofNullable()로 채워서 오지만, Java에서 직접 만들 때는 null을 그냥 omitted()로 봄
	public PostingDraftInput {
		semester = normalize(semester);
		region = normalize(region);
		fee = normalize(fee);
		eligibilityNote = normalize(eligibilityNote);
		activityStartedOn = normalize(activityStartedOn);
		activityEndedOn = normalize(activityEndedOn);
	}

	private static <T> ArgumentValue<T> normalize(ArgumentValue<T> value) {
		return value == null ? ArgumentValue.omitted() : value;
	}
}
