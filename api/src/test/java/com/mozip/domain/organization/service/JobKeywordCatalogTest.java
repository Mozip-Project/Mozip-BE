package com.mozip.domain.organization.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class JobKeywordCatalogTest {

	private final ObjectMapper objectMapper = new ObjectMapper();
	private final JobKeywordCatalog catalog = new JobKeywordCatalog(objectMapper);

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
	@DisplayName("배포 데이터에는 전체 21개 분류의 중복 없는 코드 매핑과 입력 가능한 키워드가 있다")
	void validatesBundledSourceData() throws IOException {
		try (InputStream input = new ClassPathResource("keywords/saramin-job-keywords.json").getInputStream()) {
			JsonNode root = objectMapper.readTree(input);
			assertThat(root.path("source").asString()).isEqualTo("https://oapi.saramin.co.kr/guide/code-table5");
			assertThat(root.path("retrievedAt").asString()).matches("\\d{4}-\\d{2}-\\d{2}");
			assertThat(root.path("categoryCount").asInt()).isEqualTo(21);
			assertThat(root.path("keywords").size()).isEqualTo(2178);
			Set<Integer> categories = new HashSet<>();
			Set<String> codes = new HashSet<>();
			Set<String> names = new HashSet<>();
			for (JsonNode keyword : root.path("keywords")) {
				categories.add(keyword.path("categoryCode").asInt());
				assertThat(codes.add(keyword.path("categoryCode").asInt() + ":" + keyword.path("code").asInt())).isTrue();
				assertThat(keyword.path("categoryName").asString()).isNotBlank();
				String name = keyword.path("name").asString();
				assertThat(name).isNotBlank().hasSizeLessThanOrEqualTo(20);
				names.add(name);
			}
			assertThat(categories).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(2, 22).boxed().toList());
			assertThat(names).hasSize(2015);
		}
	}

}
