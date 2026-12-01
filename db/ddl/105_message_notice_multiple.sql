-- 105_message_notice_multiple.sql
-- 공지(NOTICE)는 같은 공고에 여러 번 보낼 수 있어야 해서, 기존 전체 unique를
-- DOC_RESULT/INTERVIEW/FINAL_RESULT에만 적용되는 부분 unique 인덱스로 바꿈
-- JPA로 표현할 수 없어 DDL에만 있음 (Message 엔티티의 @UniqueConstraint는 제거)

alter table messages drop constraint if exists uk_messages_posting_id_type_target;
create unique index if not exists uk_messages_posting_id_type_target on messages (posting_id, type, target)
    where type <> 'NOTICE';
