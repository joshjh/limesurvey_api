package org.limesurvey.client.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;

/** Writes survey snapshots to the scio_limesurvey schema using prepared statements only. */
public final class ResultsRepository implements AutoCloseable {
    private static final int BATCH_SIZE = 1000;
    private static final String t_schema = "scio_limesurvey.";

    private final Connection connection;

    public ResultsRepository(DbConfig config) throws SQLException {
        this(DriverManager.getConnection(config.url(), config.user(), config.password()));
    }

    ResultsRepository(Connection connection) throws SQLException {
        this.connection = connection;
        this.connection.setAutoCommit(false);
    }

    public void installSchema() throws SQLException, IOException {
        String ddl;
        try (InputStream in = ResultsRepository.class.getResourceAsStream("/schema.sql")) {
            if (in == null) {
                throw new IOException("schema.sql is missing from the application");
            }
            ddl = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute(ddl);
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        }
    }

    public long startRun() throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO " + t_schema + "sync_run DEFAULT VALUES RETURNING run_id");
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            long id = rs.getLong(1);
            connection.commit();
            return id;
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        }
    }

    public void finishRun(long runId, String status, int seen, int synced, String error) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("UPDATE " + t_schema
                + "sync_run SET finished_at = now(), status = ?, surveys_seen = ?, surveys_synced = ?, error = ?"
                + " WHERE run_id = ?")) {
            ps.setString(1, status);
            ps.setInt(2, seen);
            ps.setInt(3, synced);
            ps.setString(4, error);
            ps.setLong(5, runId);
            ps.executeUpdate();
            connection.commit();
        } catch (SQLException e) {
            connection.rollback();
            throw e;
        }
    }

    /** Replaces the stored state of one survey in a single transaction. */
    public void replaceSurvey(long runId, SurveyData data) throws SQLException {
        try {
            upsertSurvey(runId, data);
            deleteChildren(data.surveyId);
            insertGroups(data);
            insertQuestions(data);
            insertResponses(data);
            connection.commit();
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }
    }

    private void upsertSurvey(long runId, SurveyData d) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("INSERT INTO " + t_schema
                + "survey (survey_id, title, active, start_date, expires, survey_group_id, base_language,"
                + " last_run_id, synced_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now())"
                + " ON CONFLICT (survey_id) DO UPDATE SET title = EXCLUDED.title, active = EXCLUDED.active,"
                + " start_date = EXCLUDED.start_date, expires = EXCLUDED.expires,"
                + " survey_group_id = EXCLUDED.survey_group_id, base_language = EXCLUDED.base_language,"
                + " last_run_id = EXCLUDED.last_run_id, synced_at = now()")) {
            ps.setInt(1, d.surveyId);
            ps.setString(2, d.title);
            ps.setBoolean(3, d.active);
            setTimestamp(ps, 4, d.startDate);
            setTimestamp(ps, 5, d.expires);
            setInt(ps, 6, d.surveyGroupId);
            ps.setString(7, d.baseLanguage);
            ps.setLong(8, runId);
            ps.executeUpdate();
        }
    }

    private void deleteChildren(int surveyId) throws SQLException {
        for (String table : new String[] {"response", "question", "question_group"}) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "DELETE FROM " + t_schema + table + " WHERE survey_id = ?")) {
                ps.setInt(1, surveyId);
                ps.executeUpdate();
            }
        }
    }

    private void insertGroups(SurveyData d) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("INSERT INTO " + t_schema
                + "question_group (group_id, survey_id, title, group_order) VALUES (?, ?, ?, ?)")) {
            int pending = 0;
            for (SurveyData.Group g : d.groups) {
                ps.setInt(1, g.groupId);
                ps.setInt(2, d.surveyId);
                ps.setString(3, g.title);
                setInt(ps, 4, g.order);
                ps.addBatch();
                if (++pending % BATCH_SIZE == 0) {
                    ps.executeBatch();
                }
            }
            ps.executeBatch();
        }
    }

    private void insertQuestions(SurveyData d) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("INSERT INTO " + t_schema
                + "question (question_id, survey_id, group_id, parent_id, code, type, text, mandatory,"
                + " question_order) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            int pending = 0;
            for (SurveyData.Question q : d.questions) {
                ps.setInt(1, q.questionId);
                ps.setInt(2, d.surveyId);
                setInt(ps, 3, q.groupId);
                setInt(ps, 4, q.parentId);
                ps.setString(5, q.code);
                ps.setString(6, q.type);
                ps.setString(7, q.text);
                ps.setString(8, q.mandatory);
                setInt(ps, 9, q.order);
                ps.addBatch();
                if (++pending % BATCH_SIZE == 0) {
                    ps.executeBatch();
                }
            }
            ps.executeBatch();
        }
    }

    private void insertResponses(SurveyData d) throws SQLException {
        try (PreparedStatement rs = connection.prepareStatement("INSERT INTO " + t_schema
                + "response (survey_id, response_id, submit_date, last_page, start_language, completed, raw)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)");
             PreparedStatement as = connection.prepareStatement("INSERT INTO " + t_schema
                + "answer (survey_id, response_id, field_code, question_id, value) VALUES (?, ?, ?, ?, ?)")) {
            int pendingResponses = 0;
            for (SurveyData.Response r : d.responses) {
                rs.setInt(1, d.surveyId);
                rs.setLong(2, r.responseId);
                setTimestamp(rs, 3, r.submitDate);
                setInt(rs, 4, r.lastPage);
                rs.setString(5, r.startLanguage);
                rs.setBoolean(6, r.completed);
                rs.setString(7, r.rawJson);
                rs.addBatch();
                pendingResponses++;
                // Flush responses before their answers so the foreign key is satisfied.
                if (pendingResponses >= BATCH_SIZE) {
                    rs.executeBatch();
                    as.executeBatch();
                    pendingResponses = 0;
                }
                for (SurveyData.Answer a : r.answers) {
                    as.setInt(1, d.surveyId);
                    as.setLong(2, r.responseId);
                    as.setString(3, a.fieldCode);
                    setInt(as, 4, a.questionId);
                    as.setString(5, a.value);
                    as.addBatch();
                }
            }
            rs.executeBatch();
            as.executeBatch();
        }
    }

    private static void setInt(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static void setTimestamp(PreparedStatement ps, int index, LocalDateTime value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.TIMESTAMP);
        } else {
            ps.setTimestamp(index, Timestamp.valueOf(value));
        }
    }

    @Override
    public void close() throws SQLException {
        connection.close();
    }
}
