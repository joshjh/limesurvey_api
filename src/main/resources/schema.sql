CREATE SCHEMA IF NOT EXISTS scio_limesurvey;

CREATE TABLE IF NOT EXISTS scio_limesurvey.sync_run (
    run_id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    started_at     timestamptz NOT NULL DEFAULT now(),
    finished_at    timestamptz,
    status         text NOT NULL DEFAULT 'running'
                   CHECK (status IN ('running', 'success', 'partial', 'failed')),
    surveys_seen   integer NOT NULL DEFAULT 0,
    surveys_synced integer NOT NULL DEFAULT 0,
    error          text
);

CREATE TABLE IF NOT EXISTS scio_limesurvey.survey (
    survey_id       integer PRIMARY KEY,
    title           text,
    active          boolean NOT NULL DEFAULT false,
    start_date      timestamp,
    expires         timestamp,
    survey_group_id integer,
    base_language   text,
    last_run_id     bigint REFERENCES scio_limesurvey.sync_run (run_id),
    synced_at       timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS scio_limesurvey.question_group (
    group_id    integer PRIMARY KEY,
    survey_id   integer NOT NULL REFERENCES scio_limesurvey.survey (survey_id) ON DELETE CASCADE,
    title       text,
    group_order integer
);
CREATE INDEX IF NOT EXISTS question_group_survey_idx ON scio_limesurvey.question_group (survey_id);

CREATE TABLE IF NOT EXISTS scio_limesurvey.question (
    question_id    integer PRIMARY KEY,
    survey_id      integer NOT NULL REFERENCES scio_limesurvey.survey (survey_id) ON DELETE CASCADE,
    group_id       integer,
    parent_id      integer,
    code           text NOT NULL,
    type           text,
    text           text,
    mandatory      text,
    question_order integer
);
CREATE INDEX IF NOT EXISTS question_survey_idx ON scio_limesurvey.question (survey_id);

CREATE TABLE IF NOT EXISTS scio_limesurvey.response (
    survey_id      integer NOT NULL REFERENCES scio_limesurvey.survey (survey_id) ON DELETE CASCADE,
    response_id    bigint NOT NULL,
    submit_date    timestamp,
    last_page      integer,
    start_language text,
    completed      boolean NOT NULL,
    raw            jsonb NOT NULL,
    synced_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (survey_id, response_id)
);

CREATE TABLE IF NOT EXISTS scio_limesurvey.answer (
    survey_id   integer NOT NULL,
    response_id bigint NOT NULL,
    field_code  text NOT NULL,
    question_id integer,
    value       text NOT NULL,
    PRIMARY KEY (survey_id, response_id, field_code),
    FOREIGN KEY (survey_id, response_id)
        REFERENCES scio_limesurvey.response (survey_id, response_id) ON DELETE CASCADE
);
CREATE INDEX IF NOT EXISTS answer_question_idx ON scio_limesurvey.answer (survey_id, question_id);
