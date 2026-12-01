-- 159_application_profile_fields.sql
-- 지원서 작성 화면 이어 쓰기/제출에 필요한 학과, 학년, 프로필 사진 컬럼을 applications에 추가함

alter table applications add column if not exists department varchar(100);
alter table applications add column if not exists grade varchar(30)
    check (grade in ('FIRST', 'SECOND', 'THIRD', 'FOURTH', 'FIFTH_OR_ABOVE', 'GRADUATION_DEFERRED'));
alter table applications add column if not exists profile_image_key varchar(500);
