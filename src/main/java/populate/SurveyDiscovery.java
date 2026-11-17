package populate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.limesurvey.client.LimeSurveyException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SurveyDiscovery {
    private final PopulateRpc rpc;

    SurveyDiscovery(PopulateRpc rpc) {
        this.rpc = rpc;
    }

    Map<String, Survey> inspect(List<String> titles) throws IOException, InterruptedException {
        Set<String> wanted = Set.copyOf(titles);
        if (wanted.size() != titles.size()) {
            throw new IllegalArgumentException("Survey titles must be distinct");
        }
        Map<String, JsonNode> matches = new HashMap<>();
        for (JsonNode node : list("list_surveys", null, null)) {
            if (!node.isObject() || !node.path("surveyls_title").isTextual()) {
                throw new LimeSurveyException("list_surveys returned a survey without a valid title");
            }
            String title = node.path("surveyls_title").textValue();
            if (wanted.contains(title)) {
                if (matches.putIfAbsent(title, node) != null) {
                    throw new LimeSurveyException("More than one survey has the title: " + title);
                }
            }
        }

        Map<String, Survey> result = new LinkedHashMap<>();
        for (String title : titles) {
            JsonNode match = matches.get(title);
            if (match != null) {
                result.put(title, inspectSurvey(match));
            }
        }
        return result;
    }

    private Survey inspectSurvey(JsonNode node) throws IOException, InterruptedException {
        int id = positiveInteger(node.get("sid"), "survey ID");
        String active = node.path("active").asText();
        if (!"Y".equals(active) && !"N".equals(active)) {
            throw new LimeSurveyException("Survey " + id + " has an invalid active status");
        }
        JsonNode properties = rpc.call("get_survey_properties", id, List.of("language"));
        JsonNode language = properties.get("language");
        if (!properties.isObject() || language == null || !language.isTextual() || language.textValue().isEmpty()) {
            throw new LimeSurveyException("Survey " + id + " has no valid base language");
        }

        List<Group> groups = new ArrayList<>();
        Map<Integer, Group> groupsById = new HashMap<>();
        for (JsonNode group : list("list_groups", id, null)) {
            int groupId = positiveInteger(group.get("gid"), "group ID");
            Group current = new Group(groupId, nonNegativeInteger(group.get("group_order"), "group order"));
            if (groupsById.putIfAbsent(groupId, current) != null) {
                throw new LimeSurveyException("Survey " + id + " has duplicate group IDs");
            }
            groups.add(current);
        }

        List<Question> questions = new ArrayList<>();
        Set<Integer> questionIds = new java.util.HashSet<>();
        for (JsonNode question : list("list_questions", id, null, null)) {
            int questionId = positiveInteger(question.get("qid"), "question ID");
            if (!questionIds.add(questionId)) {
                throw new LimeSurveyException("Survey " + id + " has duplicate question IDs");
            }
            int parentId = nonNegativeInteger(question.get("parent_qid"), "question parent ID");
            if (parentId != 0) {
                continue;
            }
            int groupId = positiveInteger(question.get("gid"), "question group ID");
            Group group = groupsById.get(groupId);
            if (group == null) {
                throw new LimeSurveyException("Survey " + id + " has a question in an unknown group");
            }
            questions.add(new Question(questionId, group, nonNegativeInteger(
                    question.get("question_order"), "question order")));
        }
        return new Survey(id, "Y".equals(active), language.textValue(), groups, questions);
    }

    private ArrayNode list(String method, Object... args) throws IOException, InterruptedException {
        JsonNode result;
        try {
            result = rpc.call(method, args);
        } catch (LimeSurveyException e) {
            if ("ERR_NO_DATA".equals(e.getErrorCode())) {
                return JsonNodeFactory.instance.arrayNode();
            }
            throw e;
        }
        if (!result.isArray()) {
            throw new LimeSurveyException(method + " returned an invalid list");
        }
        return (ArrayNode) result;
    }

    private static int positiveInteger(JsonNode value, String name) throws LimeSurveyException {
        int result = nonNegativeInteger(value, name);
        if (result == 0) {
            throw new LimeSurveyException("Invalid " + name);
        }
        return result;
    }

    private static int nonNegativeInteger(JsonNode value, String name) throws LimeSurveyException {
        if (value == null || (!value.isIntegralNumber() && !value.isTextual())) {
            throw new LimeSurveyException("Invalid " + name);
        }
        String text = value.asText();
        try {
            int result = Integer.parseInt(text);
            if (result >= 0) {
                return result;
            }
        } catch (NumberFormatException e) {
            throw new LimeSurveyException("Invalid " + name);
        }
        throw new LimeSurveyException("Invalid " + name);
    }

    static final class Survey {
        final int id;
        final boolean active;
        final String language;
        final List<Group> groups;
        final List<Question> questions;

        Survey(int id, boolean active, String language, List<Group> groups, List<Question> questions) {
            this.id = id;
            this.active = active;
            this.language = language;
            this.groups = List.copyOf(groups);
            this.questions = List.copyOf(questions);
        }
    }

    static final class Group {
        final int id;
        final int order;

        Group(int id, int order) {
            this.id = id;
            this.order = order;
        }
    }

    static final class Question {
        final int id;
        final Group group;
        final int order;

        Question(int id, Group group, int order) {
            this.id = id;
            this.group = group;
            this.order = order;
        }
    }
}
