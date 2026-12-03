-- 217_notification_application.sql
-- 결과 안내/공지 알림이 가리키는 지원서. 메시지를 어느 지원서(포지션) 기준으로 치환해 보여줄지 찾는 데 씀
-- #201에서 추가했으나 develop에 #212(212_postings_title_trigram.sql)가 먼저 들어가 파일 순서가 안 맞아 #217로 다시 번호 매김

alter table notifications add column if not exists application_id bigint;
alter table notifications add constraint fk_notifications_application_id foreign key (application_id) references applications;
