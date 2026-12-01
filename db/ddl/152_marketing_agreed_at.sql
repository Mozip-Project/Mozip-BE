-- 152_marketing_agreed_at.sql
-- 마케팅 수신 동의/철회 시각 컬럼 추가. 기존 회원은 가입 시 약관 동의 시각(terms_agreed_at)으로 채움

alter table users add column if not exists marketing_agreed_at timestamp(6);
update users set marketing_agreed_at = terms_agreed_at where marketing_agreed_at is null;
alter table users alter column marketing_agreed_at set not null;
