package com.mozip.domain.file.repository;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;

// worker는 API 서비스를 호출하지 않고 참조 중인 이미지 키만 조건부 교체한다
@Repository
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ImageReferenceRepository {

	private final JdbcTemplate jdbcTemplate;

	public List<String> findOriginalKeysAfter(String cursor, int limit) {
		return jdbcTemplate.queryForList("""
			select file_key from (
				select logo_url as file_key from organizations where logo_url like 'org-logo/%'
				union
				select profile_image_url from users where profile_image_url like 'profile-image/%'
				union
				select url from posting_images where url like 'posting-image/%'
			) images
			where file_key > ? and lower(file_key) ~ '\\.(jpg|jpeg|png)$'
			order by file_key limit ?
			""", String.class, cursor, limit);
	}

	// 변환 중 사용자가 새 이미지를 등록했다면 이전 키와 일치하지 않아 덮어쓰지 않는다
	@Transactional
	public int replace(String original, String converted) {
		int updated = jdbcTemplate.update(
			"update organizations set logo_url = ? where logo_url = ?", converted, original);
		updated += jdbcTemplate.update(
			"update users set profile_image_url = ? where profile_image_url = ?", converted, original);
		return updated + jdbcTemplate.update(
			"update posting_images set url = ? where url = ?", converted, original);
	}
}
