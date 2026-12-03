-- 212_postings_title_trigram.sql
-- 공고 제목 부분 검색의 전체 스캔을 줄인다. 실행계획 측정은 docs/performance/README.md 참고.
-- JPA로 표현할 수 없는 PostgreSQL trigram 연산자 클래스를 DDL로 관리한다.
create extension if not exists pg_trgm;
create index if not exists idx_postings_title_trgm on postings using gin (title gin_trgm_ops);
