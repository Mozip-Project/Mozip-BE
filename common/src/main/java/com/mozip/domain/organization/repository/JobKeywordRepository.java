package com.mozip.domain.organization.repository;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.mozip.domain.organization.entity.JobKeyword;

public interface JobKeywordRepository extends JpaRepository<JobKeyword, Long> {

	// 같은 이름은 한 번만 추천하며 DB 로케일에 따라 한글 정렬 순서가 달라지지 않도록 고정함
	@Query(value = "select min(k.keyword collate \"C\") from job_keywords k "
		+ "where lower(k.keyword) like :pattern escape '!' "
		+ "group by lower(k.keyword) collate \"C\" order by lower(k.keyword) collate \"C\"", nativeQuery = true)
	List<String> findKeywordsByPrefix(@Param("pattern") String pattern, Pageable pageable);

}
