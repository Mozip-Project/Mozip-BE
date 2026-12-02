package com.mozip.domain.organization.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mozip.domain.school.entity.School;
import com.mozip.domain.user.entity.User;
import com.mozip.global.common.ReviewStatus;

// 단체, 운영진 생성 시 불변 조건 검증 (DB 없이)
class OrganizationEntityTest {

	private final School school = School.create("테스트대학교", "test.ac.kr");
	private final User user = User.create("01000000000", "encoded", "테스트", false, LocalDateTime.now());

	@Test
	@DisplayName("연합 단체에는 학교를 지정할 수 없다")
	void unionWithSchool() {
		assertThatThrownBy(() -> Organization.create("연합", OrganizationType.CLUB, null, OrganizationScope.UNION,
			school, false, null, null))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(Organization.create("연합", OrganizationType.CLUB, null, OrganizationScope.UNION, null, false, null,
			null))
			.isNotNull();
	}

	@Test
	@DisplayName("학생회는 세부 구분을 비워 둘 수 있고, 그 외 단체에는 세부 구분을 지정할 수 없다")
	void councilLevel() {
		assertThatThrownBy(() -> Organization.create("동아리", OrganizationType.CLUB, CouncilLevel.COLLEGE,
			OrganizationScope.CAMPUS, school, false, null, null))
			.isInstanceOf(IllegalArgumentException.class);

		Organization council = Organization.create("총학", OrganizationType.STUDENT_COUNCIL, CouncilLevel.UNIVERSITY,
			OrganizationScope.CAMPUS, school, false, null, null);
		Organization noLevel = Organization.create("학생회", OrganizationType.STUDENT_COUNCIL, null,
			OrganizationScope.CAMPUS, school, false, null, null);

		assertThat(council.getCouncilLevel()).isEqualTo(CouncilLevel.UNIVERSITY);
		assertThat(council.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
		assertThat(noLevel.getCouncilLevel()).isNull();
	}

	@Test
	@DisplayName("미승인된 단체를 다시 등록하면 정보가 바뀌고 PENDING이 되며 이전 사유는 지워진다")
	void resubmit() {
		Organization organization = campus(false);
		organization.reject("증빙 자료가 확인되지 않습니다.");

		organization.resubmit("새 이름", OrganizationType.ACADEMIC, null, OrganizationScope.UNION, null,
			"new@example.com", "https://example.com/proof", null);

		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
		assertThat(organization.getRejectReason()).isNull();
		assertThat(organization.getName()).isEqualTo("새 이름");
		assertThat(organization.getType()).isEqualTo(OrganizationType.ACADEMIC);
		assertThat(organization.getSchool()).isNull();
		assertThat(organization.getEmail()).isEqualTo("new@example.com");
		assertThat(organization.getProofLink()).isEqualTo("https://example.com/proof");
	}

	@Test
	@DisplayName("미승인 상태가 아니면 다시 등록할 수 없고, 연합 단체에 학교를 넣어도 거부한다")
	void resubmitRejected() {
		Organization pending = campus(false);
		Organization rejected = campus(false);
		rejected.reject("사유");

		assertThatThrownBy(() -> pending.resubmit("이름", OrganizationType.CLUB, null, OrganizationScope.CAMPUS,
			school, "a@example.com", null, null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> rejected.resubmit("이름", OrganizationType.CLUB, null, OrganizationScope.UNION,
			school, "a@example.com", null, null)).isInstanceOf(IllegalArgumentException.class);
		assertThat(rejected.getReviewStatus()).isEqualTo(ReviewStatus.REJECTED);
	}

	@Test
	@DisplayName("개설 완료 안내 확인은 승인된 단체만 가능하고 처음 본 시각을 유지한다")
	void markApprovalNoticeSeen() {
		Organization organization = campus(false);
		LocalDateTime first = LocalDateTime.of(2026, 12, 1, 10, 0);

		assertThatThrownBy(() -> organization.markApprovalNoticeSeen(first))
			.isInstanceOf(IllegalArgumentException.class);

		organization.approve();
		organization.markApprovalNoticeSeen(first);
		organization.markApprovalNoticeSeen(first.plusDays(1));

		assertThat(organization.getApprovalNoticeSeenAt()).isEqualTo(first);
	}

	@Test
	@DisplayName("팀 없는 단체의 운영진에는 팀을 지정할 수 없다")
	void teamInNoTeamOrganization() {
		Organization organization = campus(true);
		Team team = Team.create(organization, "기획팀", 0);

		assertThatThrownBy(() -> Member.create(organization, user, team, MemberRole.OPERATOR))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(Member.create(organization, user, null, MemberRole.OPERATOR).getTeam()).isNull();
	}

	@Test
	@DisplayName("다른 단체의 팀은 운영진에 지정할 수 없다")
	void teamOfOtherOrganization() {
		Organization organization = campus(false);
		Team otherTeam = Team.create(campus(false), "기획팀", 0);

		assertThatThrownBy(() -> Member.create(organization, user, otherTeam, MemberRole.OPERATOR))
			.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("같은 단체의 팀은 운영진에 지정할 수 있다")
	void teamOfSameOrganization() {
		Organization organization = campus(false);
		Team team = Team.create(organization, "기획팀", 0);

		assertThat(Member.create(organization, user, team, MemberRole.OPERATOR).getTeam()).isEqualTo(team);
	}

	@Test
	@DisplayName("심사 대기 중인 단체를 승인하면 APPROVED가 되고 미승인 사유는 비어 있다")
	void approve() {
		Organization organization = campus(false);

		organization.approve();

		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.APPROVED);
		assertThat(organization.getRejectReason()).isNull();
		assertThat(organization.isPending()).isFalse();
	}

	@Test
	@DisplayName("심사 대기 중인 단체를 미승인하면 REJECTED가 되고 사유가 저장된다")
	void reject() {
		Organization organization = campus(false);

		organization.reject("증빙 자료가 확인되지 않습니다.");

		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.REJECTED);
		assertThat(organization.getRejectReason()).isEqualTo("증빙 자료가 확인되지 않습니다.");
	}

	@Test
	@DisplayName("미승인 사유가 비었거나 500자를 넘으면 거부하고 상태는 PENDING으로 남는다")
	void rejectReasonRequired() {
		Organization organization = campus(false);

		assertThatThrownBy(() -> organization.reject(null)).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> organization.reject("  ")).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> organization.reject("가".repeat(Organization.REJECT_REASON_MAX_LENGTH + 1)))
			.isInstanceOf(IllegalArgumentException.class);
		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.PENDING);
		assertThat(organization.getRejectReason()).isNull();
	}

	@Test
	@DisplayName("이미 승인된 단체는 다시 승인하거나 미승인할 수 없다")
	void reviewApprovedAgain() {
		Organization organization = campus(false);
		organization.approve();

		assertThatThrownBy(organization::approve).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> organization.reject("사유")).isInstanceOf(IllegalArgumentException.class);
		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.APPROVED);
		assertThat(organization.getRejectReason()).isNull();
	}

	@Test
	@DisplayName("이미 미승인된 단체는 승인하거나 사유를 바꿔 다시 미승인할 수 없다")
	void reviewRejectedAgain() {
		Organization organization = campus(false);
		organization.reject("처음 사유");

		assertThatThrownBy(organization::approve).isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> organization.reject("다른 사유")).isInstanceOf(IllegalArgumentException.class);
		assertThat(organization.getReviewStatus()).isEqualTo(ReviewStatus.REJECTED);
		assertThat(organization.getRejectReason()).isEqualTo("처음 사유");
	}

	private Organization campus(boolean noTeam) {
		return Organization.create("교내 동아리", OrganizationType.CLUB, null, OrganizationScope.CAMPUS, school, noTeam,
			null, null);
	}

	@Test
	@DisplayName("운영진을 내보내면 leftAt이 찍히고, 이미 나간 운영진은 다시 내보낼 수 없다")
	void leave() {
		Member member = Member.create(campus(true), user, null, MemberRole.OPERATOR);
		LocalDateTime now = LocalDateTime.now();

		member.leave(now);

		assertThat(member.getLeftAt()).isEqualTo(now);
		assertThatThrownBy(() -> member.leave(now)).isInstanceOf(IllegalStateException.class);
	}

}
