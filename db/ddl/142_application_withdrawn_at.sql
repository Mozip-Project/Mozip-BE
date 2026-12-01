-- 142_application_withdrawn_at.sql
-- 회원 탈퇴 시 제출된 지원서를 취소 표시하기 위한 컬럼 추가 (데이터는 그대로 두고 withdrawn_at만 채움)

alter table applications add column if not exists withdrawn_at timestamp(6);
