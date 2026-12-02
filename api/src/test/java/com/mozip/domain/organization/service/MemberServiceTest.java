package com.mozip.domain.organization.service;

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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.organization.OrganizationTestFixtures;
import com.mozip.domain.organization.entity.Member;
import com.mozip.domain.organization.entity.MemberRole;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.exception.MemberErrorCode;
import com.mozip.domain.organization.exception.MemberReason;
import com.mozip.domain.organization.exception.OrganizationErrorCode;
import com.mozip.domain.organization.repository.MemberRepository;
import com.mozip.domain.organization.repository.OrganizationEmailVerificationCodeRepository;
import com.mozip.domain.user.entity.Authority;
import com.mozip.domain.user.entity.Role;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;
import com.mozip.global.exception.BusinessException;
import com.mozip.global.exception.CommonErrorCode;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class MemberServiceTest {

	@Autowired
	private MemberService memberService;

	@Autowired
	private OrganizationService organizationService;

	@Autowired
	private OrganizationEmailVerificationCodeRepository emailCodeRepository;

	@Autowired
	private OrganizationAccessChecker accessChecker;

	@Autowired
	private UserRepository userRepository;

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	private User representative;
	private User operator;
	private User outsider;
	private Organization organization;
	private Member representativeMember;
	private Member operatorMember;

	@BeforeEach
	void setUp() {
		representative = userRepository.save(User.create("01099990021", "encoded", "대표자", false, LocalDateTime.now()));
		operator = userRepository.save(User.create("01099990022", "encoded", "운영진", false, LocalDateTime.now()));
		outsider = userRepository.save(User.create("01099990023", "encoded", "외부인", false, LocalDateTime.now()));
		organization = OrganizationTestFixtures.create(organizationService, emailCodeRepository, representative.getId(),
			OrganizationTestFixtures.unionClub());
		representativeMember = memberRepository.findAllByUserIdAndLeftAtIsNull(representative.getId()).getFirst();
		operatorMember = memberRepository.save(Member.create(organization, operator, null, MemberRole.OPERATOR));
	}

	@Test
	@DisplayName("운영진 목록은 대표자 먼저, 그 뒤 합류일 순이고 내보낸 운영진은 빠진다")
	void getMembers() {
		User later = userRepository.save(User.create("01099990024", "encoded", "나중 합류", false, LocalDateTime.now()));
		Member laterMember = memberRepository.save(Member.create(organization, later, null, MemberRole.OPERATOR));
		memberRepository.flush();
		// 합류일이 늦은 대표자도 먼저 나오는지 확인
		jdbcTemplate.update("update members set created_at = created_at + interval '1 day' where id = ?",
			representativeMember.getId());

		List<Member> members = memberService.getMembers(operator.getId(), organization.getId());

		assertThat(members).extracting(Member::getId)
			.containsExactly(representativeMember.getId(), operatorMember.getId(), laterMember.getId());

		memberService.removeMember(representative.getId(), operatorMember.getId());

		assertThat(memberService.getMembers(representative.getId(), organization.getId()))
			.extracting(Member::getId)
			.containsExactly(representativeMember.getId(), laterMember.getId());
	}

	@Test
	@DisplayName("단체 운영진이 아니면 목록을 볼 수 없고(COMMON_403), 없는 단체면 ORG_404다")
	void getMembersForbiddenOrNotFound() {
		assertThatThrownBy(() -> memberService.getMembers(outsider.getId(), organization.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));
		assertThatThrownBy(() -> memberService.getMembers(representative.getId(), Long.MAX_VALUE))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(OrganizationErrorCode.ORGANIZATION_NOT_FOUND));
	}

	@Test
	@DisplayName("대표자가 운영진을 내보내면 leftAt이 찍히고 소속 검사에서 빠지며 lastRole이 APPLICANT가 된다")
	void removeMember() {
		memberService.removeMember(representative.getId(), operatorMember.getId());

		assertThat(operatorMember.getLeftAt()).isNotNull();
		assertThat(accessChecker.isOperatorOf(operator.getId(), organization.getId())).isFalse();
		assertThat(memberRepository.findAllWithOrganizationAndTeamByUserId(operator.getId())).isEmpty();
		assertThat(operator.getLastRole()).isEqualTo(Role.APPLICANT);
	}

	@Test
	@DisplayName("내보낸 회원에게 다른 단체 소속이 남아 있으면 lastRole을 그대로 둔다")
	void removeMemberKeepsLastRoleWhenStillOperator() {
		User dual = userRepository.save(User.of("01099990025", "encoded", "두 단체 운영진", Authority.USER, Role.OPERATOR,
			false, LocalDateTime.now()));
		Member dualMember = memberRepository.save(Member.create(organization, dual, null, MemberRole.OPERATOR));
		OrganizationTestFixtures.create(organizationService, emailCodeRepository, dual.getId(),
			OrganizationTestFixtures.unionClub());

		memberService.removeMember(representative.getId(), dualMember.getId());

		assertThat(dual.getLastRole()).isEqualTo(Role.OPERATOR);
	}

	@Test
	@DisplayName("내보낸 회원은 같은 단체에 다시 등록할 수 있다 (부분 unique index)")
	void rejoinAfterRemoval() {
		memberService.removeMember(representative.getId(), operatorMember.getId());
		// 내보내기를 먼저 DB에 반영
		memberRepository.flush();

		Member rejoined = memberRepository.saveAndFlush(
			Member.create(organization, operator, null, MemberRole.OPERATOR));

		assertThat(rejoined.getId()).isNotEqualTo(operatorMember.getId());
		assertThat(accessChecker.isOperatorOf(operator.getId(), organization.getId())).isTrue();
	}

	@Test
	@DisplayName("대표자가 아닌 운영진은 내보낼 수 없고(COMMON_403), 소속이 아닌 사람에게는 운영진이 있어도 MEMBER_404다")
	void removeMemberForbidden() {
		assertThatThrownBy(() -> memberService.removeMember(operator.getId(), representativeMember.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(CommonErrorCode.FORBIDDEN));
		assertThatThrownBy(() -> memberService.removeMember(outsider.getId(), operatorMember.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
		assertThat(operatorMember.getLeftAt()).isNull();
	}

	@Test
	@DisplayName("대표자 본인은 내보낼 수 없다 (MEMBER_409, reason REPRESENTATIVE)")
	void removeRepresentative() {
		assertThatThrownBy(() -> memberService.removeMember(representative.getId(), representativeMember.getId()))
			.isInstanceOfSatisfying(BusinessException.class, e -> {
				assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_CONFLICT);
				assertThat(e.getReason()).isEqualTo(MemberReason.REPRESENTATIVE.name());
			});
	}

	@Test
	@DisplayName("없는 운영진이나 이미 나간 운영진이면 MEMBER_404다")
	void removeMemberNotFound() {
		assertThatThrownBy(() -> memberService.removeMember(representative.getId(), Long.MAX_VALUE))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));

		memberService.removeMember(representative.getId(), operatorMember.getId());

		assertThatThrownBy(() -> memberService.removeMember(representative.getId(), operatorMember.getId()))
			.isInstanceOfSatisfying(BusinessException.class,
				e -> assertThat(e.getErrorCode()).isEqualTo(MemberErrorCode.MEMBER_NOT_FOUND));
	}

}
