package org.limesurvey.client.db;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResultsRepositoryTest {
    @Test
    void constructorDisablesAutoCommitAndCloseClosesConnection() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();

        ResultsRepository repository = new ResultsRepository(jdbc.connection);
        repository.close();

        assertFalse(jdbc.autoCommit);
        assertTrue(jdbc.closed);
    }

    @Test
    void installSchemaExecutesResourceAndCommits() throws SQLException, IOException {
        FakeJdbc jdbc = new FakeJdbc();
        ResultsRepository repository = new ResultsRepository(jdbc.connection);

        repository.installSchema();

        assertEquals(1, jdbc.commits);
        assertEquals(0, jdbc.rollbacks);
        assertTrue(jdbc.schemaSql.contains("CREATE SCHEMA IF NOT EXISTS scio_limesurvey"));
        repository.close();
    }

    @Test
    void runMethodsBindValuesAndCommit() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        ResultsRepository repository = new ResultsRepository(jdbc.connection);

        long runId = repository.startRun();
        repository.finishRun(runId, "partial", 4, 3, "one survey failed");

        assertEquals(42L, runId);
        assertEquals(2, jdbc.commits);
        assertEquals(0, jdbc.rollbacks);
        assertTrue(jdbc.statements.get(0).sql.contains("INSERT INTO scio_limesurvey.sync_run"));
        assertEquals("partial", jdbc.statements.get(1).parameters.get(1));
        assertEquals(4, jdbc.statements.get(1).parameters.get(2));
        assertEquals(3, jdbc.statements.get(1).parameters.get(3));
        assertEquals("one survey failed", jdbc.statements.get(1).parameters.get(4));
        assertEquals(42L, jdbc.statements.get(1).parameters.get(5));
        repository.close();
    }

    @Test
    void replaceSurveyWritesSnapshotInOrderAndCommits() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        ResultsRepository repository = new ResultsRepository(jdbc.connection);
        SurveyData data = surveySnapshot();

        repository.replaceSurvey(11L, data);

        assertEquals(1, jdbc.commits);
        assertEquals(0, jdbc.rollbacks);
        assertTrue(jdbc.statements.get(0).sql.startsWith("INSERT INTO scio_limesurvey.survey"));
        assertTrue(jdbc.statements.get(1).sql.startsWith("DELETE FROM scio_limesurvey.response"));
        assertTrue(jdbc.statements.get(2).sql.startsWith("DELETE FROM scio_limesurvey.question "));
        assertTrue(jdbc.statements.get(3).sql.startsWith("DELETE FROM scio_limesurvey.question_group"));

        FakeStatement survey = jdbc.statements.get(0);
        assertEquals(27, survey.parameters.get(1));
        assertEquals("Example survey", survey.parameters.get(2));
        assertEquals(11L, survey.parameters.get(8));

        FakeStatement group = jdbc.statementContaining("INSERT INTO scio_limesurvey.question_group");
        assertEquals(1, group.batches.get(0).get(1));
        assertEquals(27, group.batches.get(0).get(2));
        assertEquals("Section", group.batches.get(0).get(3));

        FakeStatement response = jdbc.statementContaining("INSERT INTO scio_limesurvey.response");
        assertEquals(99L, response.batches.get(0).get(2));
        assertEquals("{\"answer\":\"yes\"}", response.batches.get(0).get(7));

        FakeStatement answer = jdbc.statementContaining("INSERT INTO scio_limesurvey.answer");
        assertEquals("Q1", answer.batches.get(0).get(3));
        assertEquals(10, answer.batches.get(0).get(4));
        assertEquals("yes", answer.batches.get(0).get(5));
        repository.close();
    }

    @Test
    void replaceSurveyRollsBackWhenAWriteFails() throws SQLException {
        FakeJdbc jdbc = new FakeJdbc();
        jdbc.failOnSql = "INSERT INTO scio_limesurvey.question_group";
        ResultsRepository repository = new ResultsRepository(jdbc.connection);

        SQLException error = assertThrows(SQLException.class,
                () -> repository.replaceSurvey(11L, surveySnapshot()));

        assertEquals("simulated write failure", error.getMessage());
        assertEquals(0, jdbc.commits);
        assertEquals(1, jdbc.rollbacks);
        repository.close();
    }

    private static SurveyData surveySnapshot() {
        SurveyData data = new SurveyData();
        data.surveyId = 27;
        data.title = "Example survey";
        data.active = true;
        data.startDate = LocalDateTime.of(2026, 1, 2, 3, 4);
        data.baseLanguage = "en";

        SurveyData.Group group = new SurveyData.Group();
        group.groupId = 1;
        group.title = "Section";
        group.order = 2;
        data.groups.add(group);

        SurveyData.Question question = new SurveyData.Question();
        question.questionId = 10;
        question.groupId = 1;
        question.code = "Q1";
        question.type = "T";
        question.text = "Question text";
        question.mandatory = "Y";
        question.order = 1;
        data.questions.add(question);

        SurveyData.Response response = new SurveyData.Response();
        response.responseId = 99L;
        response.submitDate = LocalDateTime.of(2026, 1, 3, 4, 5);
        response.lastPage = 1;
        response.startLanguage = "en";
        response.completed = true;
        response.rawJson = "{\"answer\":\"yes\"}";

        SurveyData.Answer answer = new SurveyData.Answer();
        answer.fieldCode = "Q1";
        answer.questionId = 10;
        answer.value = "yes";
        response.answers.add(answer);
        data.responses.add(response);

        return data;
    }

    private static final class FakeJdbc {
        final List<FakeStatement> statements = new ArrayList<>();
        final Connection connection;
        boolean autoCommit = true;
        boolean closed;
        int commits;
        int rollbacks;
        String schemaSql;
        String failOnSql;

        FakeJdbc() {
            connection = proxy(Connection.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setAutoCommit" -> {
                        autoCommit = (boolean) args[0];
                        return null;
                    }
                    case "prepareStatement" -> {
                        FakeStatement statement = new FakeStatement((String) args[0], this);
                        statements.add(statement);
                        return statement.proxy;
                    }
                    case "createStatement" -> {
                        return proxy(Statement.class, (statementProxy, statementMethod, statementArgs) -> {
                            if (statementMethod.getName().equals("execute")) {
                                schemaSql = (String) statementArgs[0];
                                return true;
                            }
                            return defaultValue(statementMethod.getReturnType());
                        });
                    }
                    case "commit" -> {
                        commits++;
                        return null;
                    }
                    case "rollback" -> {
                        rollbacks++;
                        return null;
                    }
                    case "close" -> {
                        closed = true;
                        return null;
                    }
                    default -> {
                        return defaultValue(method.getReturnType());
                    }
                }
            });
        }

        FakeStatement statementContaining(String text) {
            return statements.stream()
                    .filter(statement -> statement.sql.contains(text))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("No statement contains: " + text));
        }
    }

    private static final class FakeStatement {
        final String sql;
        final FakeJdbc jdbc;
        final Map<Integer, Object> parameters = new HashMap<>();
        final List<Map<Integer, Object>> batches = new ArrayList<>();
        final PreparedStatement proxy;

        FakeStatement(String sql, FakeJdbc jdbc) {
            this.sql = sql;
            this.jdbc = jdbc;
            proxy = proxy(PreparedStatement.class, (statementProxy, method, args) -> {
                switch (method.getName()) {
                    case "setString", "setBoolean", "setInt", "setLong", "setTimestamp" -> {
                        parameters.put((Integer) args[0], args[1]);
                        return null;
                    }
                    case "setNull" -> {
                        parameters.put((Integer) args[0], null);
                        return null;
                    }
                    case "addBatch" -> {
                        batches.add(new HashMap<>(parameters));
                        return null;
                    }
                    case "executeBatch" -> {
                        if (sql.contains(jdbc.failOnSql == null ? "\u0000" : this.jdbc.failOnSql)) {
                            throw new SQLException("simulated write failure");
                        }
                        return new int[batches.size()];
                    }
                    case "executeUpdate" -> {
                        return 1;
                    }
                    case "executeQuery" -> {
                        return proxy(ResultSet.class, (resultSetProxy, resultSetMethod, resultSetArgs) -> {
                            return switch (resultSetMethod.getName()) {
                                case "next" -> true;
                                case "getLong" -> 42L;
                                default -> defaultValue(resultSetMethod.getReturnType());
                            };
                        });
                    }
                    default -> {
                        return defaultValue(method.getReturnType());
                    }
                }
            });
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0F;
        }
        if (type == double.class) {
            return 0D;
        }
        if (type == char.class) {
            return '\0';
        }
        return null;
    }
}
