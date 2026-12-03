package com.mozip.worker.image;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.file.repository.ImageReferenceRepository;
import com.mozip.domain.organization.entity.Organization;
import com.mozip.domain.organization.entity.OrganizationScope;
import com.mozip.domain.organization.entity.OrganizationType;
import com.mozip.domain.organization.repository.OrganizationRepository;
import com.mozip.domain.posting.entity.Posting;
import com.mozip.domain.posting.entity.PostingImage;
import com.mozip.domain.posting.repository.PostingImageRepository;
import com.mozip.domain.posting.repository.PostingRepository;
import com.mozip.domain.user.entity.User;
import com.mozip.domain.user.repository.UserRepository;

import jakarta.persistence.EntityManager;
import software.amazon.awssdk.services.s3.S3Client;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {
	"spring.config.location=optional:classpath:image-test.properties",
	"mail.provider=logging", "sms.provider=logging", "worker.legacy-pubsub-enabled=false",
	"images.webp.enabled=true", "images.webp.initial-delay=PT24H",
	"aws.s3.region=ap-northeast-2", "aws.s3.bucket=unused-test-bucket"
})
@Transactional
class ImageReferenceIntegrationTest {

	@Autowired ImageReferenceRepository references;
	@Autowired OrganizationRepository organizations;
	@Autowired PostingRepository postings;
	@Autowired PostingImageRepository images;
	@Autowired UserRepository users;
	@Autowired JdbcTemplate jdbc;
	@Autowired EntityManager entityManager;
	@Autowired @Qualifier("imageTaskScheduler") TaskScheduler imageScheduler;
	@Autowired @Qualifier("taskScheduler") TaskScheduler defaultScheduler;
	@MockitoBean S3Client s3;

	@Test
	@DisplayName("참조 중인 변환 대상만 쪽 단위로 읽고 세 이미지 필드를 교체한다")
	void scansAndReplacesCurrentImages() {
		Organization org = organization("org-logo/old.png");
		organization("org-logo/old.png");
		organization("org-logo/already.webp");
		organization("org-logo/vector.svg");
		organization("https://example.invalid/external.png");
		Posting posting = postings.save(Posting.create(org, "공고"));
		PostingImage image = images.save(PostingImage.create(posting, "posting-image/old.jpg", 0, true));
		User user = users.save(User.create("01012345678", "encoded", "지원자", false, LocalDateTime.now()));
		entityManager.flush();
		jdbc.update("update users set profile_image_url = ? where id = ?", "profile-image/old.PNG", user.getId());
		List<String> firstPage = references.findOriginalKeysAfter("", 2);
		assertThat(firstPage).containsExactly("org-logo/old.png", "posting-image/old.jpg");
		assertThat(references.findOriginalKeysAfter(firstPage.getLast(), 2)).containsExactly("profile-image/old.PNG");

		assertThat(references.replace("org-logo/old.png", "org-logo/webp-v1/logo.webp")).isEqualTo(2);
		assertThat(references.replace("posting-image/old.jpg", "posting-image/webp-v1/poster.webp")).isEqualTo(1);
		assertThat(references.replace("profile-image/old.PNG", "profile-image/webp-v1/profile.webp")).isEqualTo(1);
		entityManager.clear();
		assertThat(organizations.findById(org.getId()).orElseThrow().getLogoUrl()).endsWith("logo.webp");
		assertThat(images.findById(image.getId()).orElseThrow().getUrl()).endsWith("poster.webp");
		assertThat(users.findById(user.getId()).orElseThrow().getProfileImageUrl()).endsWith("profile.webp");
		assertThat(references.findOriginalKeysAfter("", 10)).isEmpty();
		assertThat(imageScheduler).isNotSameAs(defaultScheduler);
	}

	@Test
	@DisplayName("변환 중 새 로고가 등록되면 오래된 변환 결과로 덮어쓰지 않는다")
	void preservesConcurrentReplacement() {
		Organization org = organization("org-logo/old.png");
		entityManager.flush();
		assertThat(references.findOriginalKeysAfter("", 5)).contains("org-logo/old.png");
		org.updateLogo("org-logo/new.png");
		entityManager.flush();
		assertThat(references.replace("org-logo/old.png", "org-logo/webp-v1/old.webp")).isZero();
		entityManager.clear();
		assertThat(organizations.findById(org.getId()).orElseThrow().getLogoUrl()).isEqualTo("org-logo/new.png");
	}

	private Organization organization(String key) {
		Organization org = Organization.create("테스트", OrganizationType.CLUB, null, OrganizationScope.CAMPUS,
			null, true, null, null);
		org.updateLogo(key);
		return organizations.save(org);
	}
}
