-- 159_users_grade_enum.sql
-- users.grade를 integer(034)에서 varchar enum으로 바꿔 5학년 이상, 졸업 유예를 표현함.
-- 기존 1~4는 FIRST~FOURTH로, 5 이상은 FIFTH_OR_ABOVE로 옮기고 그 외(0 이하)는 null로 둠

alter table users alter column grade type varchar(30) using (
    case
        when grade = 1 then 'FIRST'
        when grade = 2 then 'SECOND'
        when grade = 3 then 'THIRD'
        when grade = 4 then 'FOURTH'
        when grade >= 5 then 'FIFTH_OR_ABOVE'
        else null
    end
);

alter table users add constraint users_grade_check
    check (grade in ('FIRST', 'SECOND', 'THIRD', 'FOURTH', 'FIFTH_OR_ABOVE', 'GRADUATION_DEFERRED'));
