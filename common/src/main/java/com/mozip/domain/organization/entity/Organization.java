package com.mozip.domain.organization.entity;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

import com.mozip.domain.school.entity.School;
import com.mozip.global.common.BaseEntity;
import com.mozip.global.common.ReviewStatus;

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

@Getter
@Entity
@Table(name = "organizations")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Organization extends BaseEntity {

	// name 컬럼 길이 (DDL, 생성 입력 최대 길이와 같음)
	public static final int NAME_MAX_LENGTH = 50;

	// reject_reason 컬럼 길이 (DDL, 디스코드 사유 입력칸 최대 길이와 같음)
	public static final int REJECT_REASON_MAX_LENGTH = 500;

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = NAME_MAX_LENGTH)
	private String name;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private OrganizationType type;

	// 학생회가 아니면 null, 학생회도 선택이라 null일 수 있음
	@Enumerated(EnumType.STRING)
	@Column(length = 30)
	private CouncilLevel councilLevel;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private OrganizationScope scope;

	// 연합이면 null
	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "school_id")
	private School school;

	@Column(nullable = false)
	private boolean noTeam;

	// 등록 심사용 증빙 (링크 또는 업로드 파일)
	@Column(length = 500)
	private String proofLink;

	// 레거시 컬럼. presigned 업로드 전에는 http(s) 주소를 그대로 저장했음. 이제는 쓰지 않지만(proofFileKey로 교체)
	// 예전 데이터 조회를 위해 남겨 둠 (proofFileKey가 없을 때만 조회 쪽에서 이 값을 씀)
	@Column(length = 500)
	private String proofFileUrl;

	// S3 fileKey (ORG_PROOF). 조회 시 GraphQL 리졸버가 presigned GET URL로 변환
	@Column(length = 500)
	private String proofFileKey;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 30)
	private ReviewStatus reviewStatus;

	// 미승인 사유, REJECTED일 때만 값이 있음
	@Column(length = REJECT_REASON_MAX_LENGTH)
	private String rejectReason;

	// 프로필, 등록 직후에는 전부 null. 필드명은 호환을 위해 유지하지만 전체 URL이 아닌 S3 fileKey를 저장함
	// (조회 시 GraphQL 리졸버가 FileService.presignGet으로 GET presigned URL을 만들어 응답)
	@Column(length = 500)
	private String logoUrl;

	@Column(length = 40)
	private String tagline;

	@Column(columnDefinition = "TEXT")
	private String description;

	// 등록할 때는 인증을 마친 메일만 들어옴 (OrganizationService)
	@Column(length = 255)
	private String email;

	// 대표자가 개설 완료(승인) 안내를 처음 확인한 시각, 아직 안 봤으면 null
	private LocalDateTime approvalNoticeSeenAt;

	private Organization(String name, OrganizationType type, CouncilLevel councilLevel, OrganizationScope scope,
		School school, boolean noTeam, String proofLink, String proofFileKey, String email) {
		this.name = name;
		this.type = type;
		this.councilLevel = councilLevel;
		this.scope = scope;
		this.school = school;
		this.noTeam = noTeam;
		this.proofLink = proofLink;
		this.proofFileKey = proofFileKey;
		this.email = email;
		this.reviewStatus = ReviewStatus.PENDING;
	}

	// 단체 메일 없이 만듦 (다른 도메인 테스트처럼 등록 절차를 거치지 않는 경우)
	public static Organization create(String name, OrganizationType type, CouncilLevel councilLevel,
		OrganizationScope scope, School school, boolean noTeam, String proofLink, String proofFileKey) {
		return create(name, type, councilLevel, scope, school, noTeam, proofLink, proofFileKey, null);
	}

	// 학생회 세부 구분은 학생회에만 넣을 수 있고 학생회도 비워 둘 수 있음
	public static Organization create(String name, OrganizationType type, CouncilLevel councilLevel,
		OrganizationScope scope, School school, boolean noTeam, String proofLink, String proofFileKey, String email) {
		requireValidKind(type, councilLevel, scope, school);
		return new Organization(name, type, councilLevel, scope, school, noTeam, proofLink, proofFileKey, email);
	}

	// 미승인된 단체의 등록 정보를 고쳐 다시 심사 대기로 돌림. 이전 사유와 개설 안내 확인 시각은 지움
	public void resubmit(String name, OrganizationType type, CouncilLevel councilLevel, OrganizationScope scope,
		School school, String email, String proofLink, String proofFileKey) {
		if (reviewStatus != ReviewStatus.REJECTED) {
			throw new IllegalArgumentException("미승인된 단체만 다시 심사를 요청할 수 있습니다. 현재 상태: " + reviewStatus);
		}
		requireValidKind(type, councilLevel, scope, school);
		this.name = name;
		this.type = type;
		this.councilLevel = councilLevel;
		this.scope = scope;
		this.school = school;
		this.email = email;
		this.proofLink = proofLink;
		this.proofFileKey = proofFileKey;
		// 재등록부터는 레거시 URL 경로를 쓰지 않음. 안 그러면 proofFileKey를 지워도 예전 값이 되살아남
		this.proofFileUrl = null;
		this.reviewStatus = ReviewStatus.PENDING;
		this.rejectReason = null;
		this.approvalNoticeSeenAt = null;
	}

	// 승인된 단체만, 이미 봤으면 처음 본 시각을 그대로 둠
	public void markApprovalNoticeSeen(LocalDateTime now) {
		if (reviewStatus != ReviewStatus.APPROVED) {
			throw new IllegalArgumentException("승인된 단체만 개설 완료 안내를 확인할 수 있습니다. 현재 상태: " + reviewStatus);
		}
		if (approvalNoticeSeenAt == null) {
			// DB는 마이크로초까지만 저장해서, 응답 값과 다시 조회한 값이 같도록 미리 자름
			this.approvalNoticeSeenAt = now.truncatedTo(ChronoUnit.MICROS);
		}
	}

	public boolean isApproved() {
		return reviewStatus == ReviewStatus.APPROVED;
	}

	public boolean isRejected() {
		return reviewStatus == ReviewStatus.REJECTED;
	}

	private static void requireValidKind(OrganizationType type, CouncilLevel councilLevel, OrganizationScope scope,
		School school) {
		if (type != OrganizationType.STUDENT_COUNCIL && councilLevel != null) {
			throw new IllegalArgumentException("학생회 세부 구분은 학생회에만 지정할 수 있습니다.");
		}
		if (scope == OrganizationScope.UNION && school != null) {
			throw new IllegalArgumentException("연합 단체에는 학교를 지정할 수 없습니다.");
		}
	}

	// fileKey를 저장 (updateOrganizationLogo 전용 입력 경로). 다른 purpose로 발급받은 키 재사용은 호출하는 쪽(OrganizationService)에서 막음
	public void updateLogo(String logoFileKey) {
		this.logoUrl = logoFileKey;
	}

	// 로고는 updateLogo로만 바꿈 (키워드, 분야, 링크는 OrganizationService에서 교체)
	public void updateProfile(String tagline, String description, String email) {
		this.tagline = tagline;
		this.description = description;
		this.email = email;
	}

	// 심사는 한 번만, PENDING이 아니면 거부
	public void approve() {
		requirePending();
		this.reviewStatus = ReviewStatus.APPROVED;
	}

	// 미승인은 사유 필수
	public void reject(String reason) {
		requirePending();
		if (reason == null || reason.isBlank()) {
			throw new IllegalArgumentException("미승인 사유는 비울 수 없습니다.");
		}
		if (reason.length() > REJECT_REASON_MAX_LENGTH) {
			throw new IllegalArgumentException("미승인 사유는 " + REJECT_REASON_MAX_LENGTH + "자를 넘을 수 없습니다.");
		}
		this.reviewStatus = ReviewStatus.REJECTED;
		this.rejectReason = reason;
	}

	public boolean isPending() {
		return reviewStatus == ReviewStatus.PENDING;
	}

	private void requirePending() {
		if (reviewStatus != ReviewStatus.PENDING) {
			throw new IllegalArgumentException("심사 대기 중인 단체만 승인하거나 미승인할 수 있습니다. 현재 상태: " + reviewStatus);
		}
	}

	public boolean isStudentCouncil() {
		return type == OrganizationType.STUDENT_COUNCIL;
	}

}
