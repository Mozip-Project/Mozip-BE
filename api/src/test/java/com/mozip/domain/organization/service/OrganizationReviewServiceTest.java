package com.mozip.domain.organization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.file.service.FileService;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.exception.OrganizationConflictReason;
import com.mozip.domain.organization.exception.OrganizationErrorCode;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.global.common.ReviewStatus;
import com.mozip.global.exception.BusinessException;

import jakarta.persistence.EntityManager;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class OrganizationReviewServiceTest {

	@Autowired
	private OrganizationReviewService reviewService;

	@Autowired
	private OrganizationRepository organizationRepository;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@MockitoBean
	private FileService fileService;

	private Long organizationId;

	@BeforeEach
	void setUp() {
		organizationId = organizationRepository.save(Organization.create("심사 대상 동아리", OrganizationType.CLUB, null,
			OrganizationScope.UNION, null, false, "https://example.com/proof", null)).getId();
	}

	@Test
	@DisplayName("심사 대기 중인 단체를 승인하면 APPROVED로 저장된다")
	void approve() {
		reviewService.approve(organizationId);

		Organization saved = reload();
		assertThat(saved.getReviewStatus()).isEqualTo(ReviewStatus.APPROVED);
		assertThat(saved.getRejectReason()).isNull();
	}

	@Test
	@DisplayName("심사 대기 중인 단체를 미승인하면 REJECTED와 사유가 저장된다")
	void reject() {
		reviewService.reject(organizationId, "증빙 자료가 확인되지 않습니다.");

		Organization saved = reload();
		assertThat(saved.getReviewStatus()).isEqualTo(ReviewStatus.REJECTED);
		assertThat(saved.getRejectReason()).isEqualTo("증빙 자료가 확인되지 않습니다.");
	}

	@Test
	@DisplayName("이미 승인된 단체를 미승인하려 하면 ORG_409 ALREADY_REVIEWED이고 상태는 그대로다")
	void rejectAfterApprove() {
		reviewService.approve(organizationId);

		assertThatThrownBy(() -> reviewService.reject(organizationId, "사유"))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException exception = (BusinessException)e;
				assertThat(exception.getErrorCode()).isEqualTo(OrganizationErrorCode.CONFLICT);
				assertThat(exception.getReason()).isEqualTo(OrganizationConflictReason.ALREADY_REVIEWED.name());
			});

		Organization saved = reload();
		assertThat(saved.getReviewStatus()).isEqualTo(ReviewStatus.APPROVED);
		assertThat(saved.getRejectReason()).isNull();
	}

	@Test
	@DisplayName("이미 미승인된 단체를 승인하려 하면 ORG_409 ALREADY_REVIEWED이고 사유도 그대로다")
	void approveAfterReject() {
		reviewService.reject(organizationId, "처음 사유");

		assertThatThrownBy(() -> reviewService.approve(organizationId))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> {
				BusinessException exception = (BusinessException)e;
				assertThat(exception.getErrorCode()).isEqualTo(OrganizationErrorCode.CONFLICT);
				assertThat(exception.getReason()).isEqualTo(OrganizationConflictReason.ALREADY_REVIEWED.name());
			});

		Organization saved = reload();
		assertThat(saved.getReviewStatus()).isEqualTo(ReviewStatus.REJECTED);
		assertThat(saved.getRejectReason()).isEqualTo("처음 사유");
	}

	@Test
	@DisplayName("없는 단체를 심사하면 ORG_404다")
	void notFound() {
		assertThatThrownBy(() -> reviewService.approve(-1L))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> assertThat(((BusinessException)e).getErrorCode())
				.isEqualTo(OrganizationErrorCode.ORGANIZATION_NOT_FOUND));
		assertThatThrownBy(() -> reviewService.getReviewStatus(-1L))
			.isInstanceOf(BusinessException.class)
			.satisfies(e -> assertThat(((BusinessException)e).getErrorCode())
				.isEqualTo(OrganizationErrorCode.ORGANIZATION_NOT_FOUND));
	}

	@Test
	@DisplayName("증빙 파일 fileKey가 있으면 누를 때마다 새 presigned GET URL을 돌려준다")
	void getProofFileUrlPresignsWhenKeyPresent() {
		String fileKey = "org-proof/2026/02/a.pdf";
		Long id = organizationRepository.save(Organization.create("증빙 파일 단체", OrganizationType.CLUB, null,
			OrganizationScope.UNION, null, false, null, fileKey)).getId();
		when(fileService.presignGet(fileKey)).thenReturn("https://presigned.example/a.pdf");

		assertThat(reviewService.getProofFileUrl(id)).isEqualTo("https://presigned.example/a.pdf");
	}

	@Test
	@DisplayName("fileKey가 없고 예전 URL만 있으면 그 값을 그대로 돌려주고 새로 서명하지 않는다")
	void getProofFileUrlFallsBackToLegacyUrl() {
		Long id = organizationRepository.save(Organization.create("레거시 증빙 단체", OrganizationType.CLUB, null,
			OrganizationScope.UNION, null, false, null, null)).getId();
		jdbcTemplate.update("update organizations set proof_file_url = ? where id = ?",
			"https://example.com/legacy.pdf", id);
		entityManager.clear();

		assertThat(reviewService.getProofFileUrl(id)).isEqualTo("https://example.com/legacy.pdf");
		verify(fileService, never()).presignGet(any());
	}

	@Test
	@DisplayName("증빙이 전혀 없으면 null을 돌려준다")
	void getProofFileUrlReturnsNullWhenNoProof() {
		Long id = organizationRepository.save(Organization.create("증빙 없는 단체", OrganizationType.CLUB, null,
			OrganizationScope.UNION, null, false, null, null)).getId();

		assertThat(reviewService.getProofFileUrl(id)).isNull();
	}

	// 영속성 컨텍스트를 비우고 DB에 저장된 값을 다시 읽음
	private Organization reload() {
		entityManager.flush();
		entityManager.clear();
		return organizationRepository.findById(organizationId).orElseThrow();
	}

}
