package com.mozip.domain.organization.service;

import java.util.List;
import java.util.Locale;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.mozip.domain.organization.repository.JobKeywordRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class JobKeywordCatalog {

	private final JobKeywordRepository jobKeywordRepository;

	public List<String> suggest(String prefix, int limit) {
		String normalized = prefix == null ? "" : prefix.strip().toLowerCase(Locale.ROOT);
		if (normalized.isEmpty() || normalized.length() > 20 || limit <= 0) {
			return List.of();
		}
		String pattern = normalized.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
		return jobKeywordRepository.findKeywordsByPrefix(pattern, PageRequest.of(0, limit));
	}

}
