-- Existing grades describe the academic year in progress at rollout.
ALTER TABLE student_profile ADD COLUMN grade_year integer NOT NULL
    DEFAULT EXTRACT(YEAR FROM (CURRENT_TIMESTAMP AT TIME ZONE 'Europe/Moscow') - INTERVAL '8 months')::integer;
