-- 159_posting_profile_photo_required.sql
-- 공고 작성 1단계에 "지원자 프로필 사진 필수" 설정을 추가함

alter table postings add column if not exists profile_photo_required boolean not null default false;
