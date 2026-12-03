package com.mozip.domain.application.dto;

import java.util.List;

import com.mozip.domain.application.entity.Application;

// myApplications 응답. applications는 tab 인자로 거른 목록, tabCounts는 항상 세 탭 모두
public record MyApplications(List<Application> applications, MyApplicationTabCounts tabCounts) {
}
