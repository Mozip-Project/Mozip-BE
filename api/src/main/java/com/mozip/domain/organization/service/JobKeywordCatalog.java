package com.mozip.domain.organization.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

// 앱과 함께 배포된 코드표를 한 번 읽으며 검색 중에는 사람인에 접속하지 않음
@Component
public class JobKeywordCatalog {

	private final List<String> keywords;

	public JobKeywordCatalog(ObjectMapper objectMapper) {
		try (InputStream input = new ClassPathResource("keywords/saramin-job-keywords.json").getInputStream()) {
			Catalog catalog = objectMapper.readValue(input, Catalog.class);
			TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
			for (JobKeyword keyword : catalog.keywords()) {
				names.add(keyword.name());
			}
			keywords = List.copyOf(names);
		} catch (IOException e) {
			throw new IllegalStateException("직무 키워드 데이터 파일을 읽을 수 없습니다.", e);
		}
	}

	public List<String> suggest(String prefix, int limit) {
		String normalized = prefix == null ? "" : prefix.strip().toLowerCase(Locale.ROOT);
		if (normalized.isEmpty() || normalized.length() > 20 || limit <= 0) {
			return List.of();
		}
		return keywords.stream()
			.filter(keyword -> keyword.toLowerCase(Locale.ROOT).startsWith(normalized))
			.limit(limit)
			.toList();
	}

	private record Catalog(String source, String retrievedAt, int categoryCount, List<JobKeyword> keywords) {
	}

	private record JobKeyword(int categoryCode, String categoryName, int code, String name) {
	}

}
