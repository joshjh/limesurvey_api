package org.limesurvey.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.limesurvey.client.db.ResultsRepository;
import org.limesurvey.client.db.SurveyData;

import java.io.IOException;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Copies the current surveys, questions and responses from LimeSurvey into Postgres.
 * Participant tokens and IP/referrer metadata are never stored.
 */
public final class SurveySync {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> EXCLUDED_FIELDS = Set.of("token", "ipaddr", "refurl");
    private static final Set<String> METADATA_FIELDS =
            Set.of("id", "submitdate", "lastpage", "startlanguage", "startdate", "datestamp", "seed");
    private static final Pattern FIELD_CODE = Pattern.compile("^([A-Za-z0-9]+)(.*)$");
    private static final int MAX_ERROR_LENGTH = 2000;

    private final LimeSurveyClient client;
    private final ResultsRepository repository;

    public SurveySync(LimeSurveyClient client, ResultsRepository repository) {
        this.client = client;
        this.repository = repository;
    }

    /** Outcome of a run; {@link #failures} is empty when every survey was copied. */
    public static final class Result {
        public long runId;
        public int surveysSeen;
        public int surveysSynced;
        public final List<String> summaries = new ArrayList<>();
        public final List<String> failures = new ArrayList<>();
    }

    public Result run() throws IOException, SQLException, InterruptedException {
        repository.installSchema();
        Result result = new Result();
        result.runId = repository.startRun();
        try {
            for (JsonNode survey : listSurveys()) {
                result.surveysSeen++;
                int surveyId = survey.path("sid").asInt(0);
                try {
                    if (surveyId <= 0) {
                        throw new LimeSurveyException("list_surveys returned a survey without a valid sid");
                    }
                    SurveyData data = fetch(surveyId, survey);
                    repository.replaceSurvey(result.runId, data);
                    result.surveysSynced++;
                    result.summaries.add("survey " + surveyId + ": " + data.counts());
                } catch (IOException | SQLException | RuntimeException e) {
                    result.failures.add((surveyId > 0 ? "survey " + surveyId : "survey list") + ": " + describe(e));
                }
            }
        } catch (IOException | RuntimeException e) {
            finish(result, "failed", describe(e));
            throw e;
        } catch (InterruptedException e) {
            finish(result, "failed", "interrupted");
            throw e;
        }
        String status = result.failures.isEmpty() ? "success" : result.surveysSynced > 0 ? "partial" : "failed";
        finish(result, status, result.failures.isEmpty() ? null : String.join("; ", result.failures));
        return result;
    }

    private void finish(Result result, String status, String error) throws SQLException {
        String text = error == null || error.length() <= MAX_ERROR_LENGTH
                ? error : error.substring(0, MAX_ERROR_LENGTH);
        repository.finishRun(result.runId, status, result.surveysSeen, result.surveysSynced, text);
    }

    private JsonNode listSurveys() throws IOException, InterruptedException {
        try {
            return client.listSurveys(null, null);
        } catch (LimeSurveyException e) {
            if ("ERR_NO_DATA".equals(e.getErrorCode())) {
                return JSON.createArrayNode();
            }
            throw e;
        }
    }

    private SurveyData fetch(int surveyId, JsonNode summary) throws IOException, InterruptedException {
        SurveyData data = new SurveyData();
        data.surveyId = surveyId;
        data.title = textOrNull(summary.get("surveyls_title"));
        data.active = "Y".equals(summary.path("active").asText());
        data.startDate = parseDateTime(textOrNull(summary.get("startdate")));
        data.expires = parseDateTime(textOrNull(summary.get("expires")));
        data.surveyGroupId = integerOrNull(summary.get("gsid"));
        data.baseLanguage = textOrNull(client.getSurveyProperties(surveyId, List.of("language")).get("language"));

        Set<Integer> seenGroups = new HashSet<>();
        for (JsonNode node : optionalList(() -> client.listGroups(surveyId, null))) {
            Integer groupId = integerOrNull(node.get("gid"));
            if (groupId == null || !seenGroups.add(groupId)) {
                continue;
            }
            SurveyData.Group group = new SurveyData.Group();
            group.groupId = groupId;
            group.title = textOrNull(node.get("group_name"));
            group.order = integerOrNull(node.get("group_order"));
            data.groups.add(group);
        }

        Set<Integer> seenQuestions = new HashSet<>();
        for (JsonNode node : optionalList(() -> client.listQuestions(surveyId, null, null))) {
            Integer questionId = integerOrNull(node.get("qid"));
            if (questionId == null || !seenQuestions.add(questionId)) {
                continue;
            }
            SurveyData.Question question = new SurveyData.Question();
            question.questionId = questionId;
            question.groupId = integerOrNull(node.get("gid"));
            Integer parent = integerOrNull(node.get("parent_qid"));
            question.parentId = parent == null || parent == 0 ? null : parent;
            question.code = textOrNull(node.get("title"));
            if (question.code == null) {
                throw new LimeSurveyException("list_questions returned a question without a code");
            }
            question.type = textOrNull(node.get("type"));
            question.text = textOrNull(node.get("question"));
            question.mandatory = textOrNull(node.get("mandatory"));
            question.order = integerOrNull(node.get("question_order"));
            data.questions.add(question);
        }

        readResponses(surveyId, data);
        return data;
    }

    private void readResponses(int surveyId, SurveyData data) throws IOException, InterruptedException {
        byte[] export;
        try {
            export = client.exportResponses(surveyId, "json", new ExportOptions());
        } catch (LimeSurveyException e) {
            // An inactive or empty survey has nothing to export.
            if ("ERR_NO_RESPONSE_TABLE".equals(e.getErrorCode()) || "ERR_NO_DATA".equals(e.getErrorCode())) {
                return;
            }
            throw e;
        }
        JsonNode root;
        try {
            root = JSON.readTree(export);
        } catch (IOException e) {
            throw new LimeSurveyException("export_responses returned malformed JSON");
        }
        JsonNode responses = root == null ? null : root.get("responses");
        if (responses == null || !responses.isArray()) {
            throw new LimeSurveyException("export_responses returned an unexpected JSON structure");
        }
        QuestionResolver resolver = new QuestionResolver(data.questions);
        Set<Long> seen = new HashSet<>();
        for (JsonNode element : responses) {
            SurveyData.Response response = toResponse(element, resolver);
            if (!seen.add(response.responseId)) {
                throw new LimeSurveyException("export_responses returned a duplicate response ID");
            }
            data.responses.add(response);
        }
    }

    private static SurveyData.Response toResponse(JsonNode element, QuestionResolver resolver)
            throws LimeSurveyException {
        String key = null;
        JsonNode fields = element;
        // Responses may be wrapped as {"<id>": {...}}.
        if (element.isObject() && !element.has("id") && element.size() == 1) {
            Map.Entry<String, JsonNode> only = element.fields().next();
            key = only.getKey();
            fields = only.getValue();
        }
        if (!fields.isObject()) {
            throw new LimeSurveyException("export_responses returned an invalid response entry");
        }
        String idText = fields.has("id") ? fields.get("id").asText() : key;
        SurveyData.Response response = new SurveyData.Response();
        try {
            response.responseId = Long.parseLong(idText);
        } catch (NumberFormatException | NullPointerException e) {
            throw new LimeSurveyException("export_responses returned a response without a valid ID");
        }
        ObjectNode raw = JSON.createObjectNode();
        for (Map.Entry<String, JsonNode> field : (Iterable<Map.Entry<String, JsonNode>>) fields::fields) {
            String name = field.getKey();
            String lower = name.toLowerCase(Locale.ROOT);
            if (EXCLUDED_FIELDS.contains(lower)) {
                continue;
            }
            raw.set(name, field.getValue());
            if (METADATA_FIELDS.contains(lower) || field.getValue().isNull()) {
                continue;
            }
            String value = field.getValue().isValueNode() ? field.getValue().asText() : field.getValue().toString();
            if (value.isEmpty()) {
                continue;
            }
            SurveyData.Answer answer = new SurveyData.Answer();
            answer.fieldCode = name;
            answer.questionId = resolver.resolve(name);
            answer.value = value;
            response.answers.add(answer);
        }
        String submit = textOrNull(fields.get("submitdate"));
        response.submitDate = parseDateTime(submit);
        response.completed = submit != null;
        String lastPage = textOrNull(fields.get("lastpage"));
        response.lastPage = lastPage == null ? null : Integer.valueOf(lastPage);
        response.startLanguage = textOrNull(fields.get("startlanguage"));
        response.rawJson = raw.toString();
        return response;
    }

    /** Maps export column codes such as Q001, Q002_SQ001 or Q002[SQ001] to question IDs. */
    private static final class QuestionResolver {
        private final Map<String, Integer> parents = new HashMap<>();
        private final Map<Integer, Map<String, Integer>> subQuestions = new HashMap<>();

        QuestionResolver(List<SurveyData.Question> questions) {
            for (SurveyData.Question q : questions) {
                if (q.parentId == null) {
                    parents.put(q.code, q.questionId);
                } else {
                    subQuestions.computeIfAbsent(q.parentId, id -> new HashMap<>()).put(q.code, q.questionId);
                }
            }
        }

        Integer resolve(String fieldCode) {
            Matcher m = FIELD_CODE.matcher(fieldCode);
            if (!m.matches()) {
                return null;
            }
            Integer parent = parents.get(m.group(1));
            if (parent == null) {
                return null;
            }
            for (String token : m.group(2).split("[^A-Za-z0-9]+")) {
                if (!token.isEmpty()) {
                    Integer sub = subQuestions.getOrDefault(parent, Map.of()).get(token);
                    return sub != null ? sub : parent;
                }
            }
            return parent;
        }
    }

    private interface Call {
        JsonNode get() throws IOException, InterruptedException;
    }

    private static Iterable<JsonNode> optionalList(Call call) throws IOException, InterruptedException {
        JsonNode result;
        try {
            result = call.get();
        } catch (LimeSurveyException e) {
            if ("ERR_NO_DATA".equals(e.getErrorCode())) {
                return List.of();
            }
            throw e;
        }
        if (!result.isArray()) {
            throw new LimeSurveyException("Expected a list in the LimeSurvey response");
        }
        return result;
    }

    private static String textOrNull(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        String text = node.asText();
        return text.isEmpty() ? null : text;
    }

    private static Integer integerOrNull(JsonNode node) {
        String text = textOrNull(node);
        return text == null ? null : Integer.valueOf(text);
    }

    private static LocalDateTime parseDateTime(String text) {
        return text == null ? null : LocalDateTime.parse(text.trim().replace(' ', 'T'));
    }

    // Avoid echoing exception messages that could contain response data or SQL values.
    private static String describe(Exception e) {
        if (e instanceof LimeSurveyException) {
            return e.getMessage();
        }
        if (e instanceof SQLException) {
            return "database error (SQLState " + ((SQLException) e).getSQLState() + ")";
        }
        return e.getClass().getSimpleName();
    }
}
