package com.mozip.domain.organization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.TestcontainersConfiguration;
import com.mozip.domain.organization.entity.JobCategory;
import com.mozip.domain.organization.entity.JobKeyword;
import com.mozip.domain.organization.repository.JobKeywordRepository;

import jakarta.persistence.EntityManager;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@Transactional
class JobKeywordCatalogTest {

	@Autowired
	private JobKeywordCatalog catalog;

	@Autowired
	private JobKeywordRepository jobKeywordRepository;

	@Autowired
	private EntityManager entityManager;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private DataSource dataSource;

	@Test
	@DisplayName("외부 접속 없이 IT, 의료, 디자인, 금융 직무를 후보로 찾는다")
	void searchesAcrossCategories() {
		assertThat(catalog.suggest("백엔드", 10)).contains("백엔드/서버개발");
		assertThat(catalog.suggest("간호", 10)).contains("간호사");
		assertThat(catalog.suggest("시각", 10)).contains("시각디자인");
		assertThat(catalog.suggest("금융", 10)).isNotEmpty();
	}

	@Test
	@DisplayName("영문 대소문자와 앞뒤 공백을 무시하고 분류가 다른 같은 이름은 한 번만 추천한다")
	void normalizesAndDeduplicates() {
		assertThat(catalog.suggest(" jaVA ", 10)).containsExactlyElementsOf(catalog.suggest("Java", 10))
			.contains("Java", "Javascript");
		assertThat(catalog.suggest("3D", 10)).containsOnlyOnce("3D");
	}

	@Test
	@DisplayName("빈 접두어와 길이 초과는 추천하지 않고 패턴 문자를 와일드카드로 해석하지 않는다")
	void rejectsEmptyOrOversizedPrefixAndMatchesLiteralCharacters() {
		assertThat(catalog.suggest(null, 10)).isEmpty();
		assertThat(catalog.suggest("  ", 10)).isEmpty();
		assertThat(catalog.suggest("가".repeat(21), 10)).isEmpty();
		assertThat(catalog.suggest("%", 10)).isEmpty();
		assertThat(catalog.suggest("_", 10)).isEmpty();
		assertThat(catalog.suggest("!", 10)).isEmpty();
		assertThat(catalog.suggest(".NET", 10)).containsExactly(".NET");
	}

	@Test
	@DisplayName("직무 후보는 사전순이며 지정한 개수를 넘지 않는다")
	void limitsResults() {
		assertThat(catalog.suggest("기", 3)).hasSize(3).isSortedAccordingTo(String.CASE_INSENSITIVE_ORDER);
		assertThat(catalog.suggest("기", 0)).isEmpty();
	}

	@Test
	@DisplayName("DDL로 전체 21개 분류와 코드 매핑 2178개를 DB에 적재한다")
	void validatesSeededDatabase() {
		assertThat(jdbcTemplate.queryForList("select code from job_categories order by code", Integer.class))
			.containsExactlyElementsOf(IntStream.rangeClosed(2, 22).boxed().toList());
		assertThat(jobKeywordRepository.count()).isEqualTo(2178);
		assertThat(jdbcTemplate.queryForObject("select count(distinct lower(keyword)) from job_keywords", Integer.class))
			.isEqualTo(2015);
		assertThat(jdbcTemplate.queryForObject("select max(length(keyword)) from job_keywords", Integer.class))
			.isLessThanOrEqualTo(20);
		assertThat(jdbcTemplate.queryForObject("select k.keyword from job_keywords k join job_categories c "
			+ "on c.id = k.category_id where c.code = 2 and k.code = 84", String.class)).isEqualTo("백엔드/서버개발");
	}

	@Test
	@DisplayName("DB에 추가한 키워드가 재시작 없이 검색되고 특수문자도 그대로 검색한다")
	void queriesLiveDatabaseAndEscapesPatterns() {
		assertThat(catalog.suggest("새직무", 10)).isEmpty();
		JobCategory category = JobCategory.create(9999, "테스트 분류");
		entityManager.persist(category);
		jobKeywordRepository.saveAndFlush(JobKeyword.create(category, 1, "새직무%_!"));
		jobKeywordRepository.saveAndFlush(JobKeyword.create(category, 2, "새직무다른항목"));
		assertThat(catalog.suggest("새직무%_!", 10)).containsExactly("새직무%_!");
	}

	@Test
	@DisplayName("초기 적재 SQL을 다시 실행해도 ID를 유지하며 코드별 명칭을 갱신한다")
	void reappliesSeedWithoutDuplicatingRows() {
		Long id = jdbcTemplate.queryForObject("select id from job_keywords where code = 84", Long.class);
		jdbcTemplate.update("update job_keywords set keyword = '이전 이름' where id = ?", id);
		Path root = Path.of("").toAbsolutePath();
		while (root != null && !Files.isDirectory(root.resolve("db/ddl"))) {
			root = root.getParent();
		}
		assertThat(root).isNotNull();
		new ResourceDatabasePopulator(new FileSystemResource(root.resolve("db/ddl/187_job_keyword_catalog.sql")))
			.execute(dataSource);
		assertThat(jobKeywordRepository.count()).isEqualTo(2178);
		assertThat(jdbcTemplate.queryForObject("select count(*) from job_categories", Integer.class)).isEqualTo(21);
		assertThat(jdbcTemplate.queryForObject("select keyword from job_keywords where id = ?", String.class, id))
			.isEqualTo("백엔드/서버개발");
	}

}
