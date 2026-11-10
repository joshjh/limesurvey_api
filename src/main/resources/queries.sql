CREATE USER limesync;
-- Set the password separately with psql's \password command.

CREATE SCHEMA IF NOT EXISTS scio_limesurvey;
grant usage on schema scio_limesurvey to limesync;
grant all on schema scio_limesurvey to limesync;

/

select
	s.survey_id AS survey_id,
	s.title AS survey_title,
	q.question_id AS question_id,
	q.text AS question_text,
	a.field_code AS answer_code,
	a.value AS answer_text
FROM scio_limesurvey.survey AS s
JOIN scio_limesurvey.question AS q ON q.survey_id = s.survey_id
LEFT JOIN scio_limesurvey.answer AS a ON a.survey_id = q.survey_id and a.question_id = q.question_id;
