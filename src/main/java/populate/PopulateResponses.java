package populate;

import com.fasterxml.jackson.databind.JsonNode;
import org.limesurvey.client.LimeSurveyException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Standalone tool; it adds sample responses to existing surveys. */
public final class PopulateResponses {
    private static final String[] PREFIXES = {
            "Mihi videtur", "Equidem puto", "Certe credo", "Mea sententia", "Ut opinor"
    };
    private static final String[] ANSWERS = {
            "consilium bonum esse.",
            "laborem utilem esse.",
            "tempus magni momenti esse.",
            "scientiam semper crescere.",
            "amicitiam multum valere.",
            "veritatem clare apparere.",
            "patientiam necessariam esse.",
            "spem in futuro manere.",
            "concordiam pacem parere.",
            "experientiam prudentiam docere."
    };
    private static final String[] SURVEY_PHRASES = {
            "Dies clarus est.", "Sol lucet.", "Aqua fluit.", "Ventus spirat.", "Avis cantat.",
            "Arbor crescit.", "Flos olet.", "Stella fulget.", "Luna splendet.", "Caelum serenum est."
    };

    private PopulateResponses() {
    }

    public static void main(String[] args) {
        try (PopulateRpc rpc = PopulateSurveys.connect(args)) {
            populate(rpc);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + PopulateSurveys.describe(e));
            PopulateSurveys.reportSuppressed(e);
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Error: request interrupted");
            PopulateSurveys.reportSuppressed(e);
            System.exit(1);
        }
    }

    private static void populate(PopulateRpc rpc) throws IOException, InterruptedException {
        JsonNode surveys = rpc.call("list_surveys", null, null);
        if (!surveys.isArray()) {
            throw new LimeSurveyException("list_surveys returned an invalid list");
        }
        List<Integer> ids = new ArrayList<>();
        Set<Integer> uniqueIds = new HashSet<>();
        for (JsonNode survey : surveys) {
            JsonNode title = survey.get("surveyls_title");
            if (title == null || !title.isTextual()) {
                throw new LimeSurveyException("list_surveys returned a survey without a valid title");
            }
            if (title.textValue().matches("Sample Population Survey [1-5]")) {
                int id = PopulateSurveys.positiveId(survey.get("sid"), "survey ID");
                if (!uniqueIds.add(id)) {
                    throw new LimeSurveyException("list_surveys returned duplicate sample survey IDs");
                }
                if (!"Y".equals(survey.path("active").asText())) {
                    throw new LimeSurveyException("Sample survey " + id + " is not active");
                }
                ids.add(id);
            }
        }
        if (ids.size() != 10) {
            throw new LimeSurveyException("Found " + ids.size() + " active sample surveys; expected exactly 10");
        }

        Map<Integer, List<String>> fieldsBySurvey = new LinkedHashMap<>();
        for (int id : ids) {
            fieldsBySurvey.put(id, questionFields(rpc, id));
        }

        int surveyIndex = 0;
        for (Map.Entry<Integer, List<String>> survey : fieldsBySurvey.entrySet()) {
            for (int response = 0; response < PREFIXES.length; response++) {
                Map<String, String> answers = new LinkedHashMap<>();
                for (int question = 0; question < ANSWERS.length; question++) {
                    answers.put(survey.getValue().get(question),
                            PREFIXES[response] + " " + ANSWERS[question] + " " + SURVEY_PHRASES[surveyIndex]);
                }
                JsonNode result;
                try {
                    result = rpc.call("add_response", survey.getKey(), answers);
                    PopulateSurveys.positiveId(result, "add_response result");
                } catch (IOException | InterruptedException | RuntimeException e) {
                    System.err.println("Response " + (response + 1) + " for survey " + survey.getKey()
                            + " may have been added; check LimeSurvey before rerunning.");
                    throw e;
                }
                System.out.println("Added response " + result.asText() + " to survey " + survey.getKey());
                if (System.out.checkError()) {
                    throw new IOException("Unable to write response IDs to standard output; check LimeSurvey before rerunning");
                }
            }
            surveyIndex++;
        }
    }

    private static List<String> questionFields(PopulateRpc rpc, int surveyId)
            throws IOException, InterruptedException {
        JsonNode questions = rpc.call("list_questions", surveyId, null, null);
        if (!questions.isArray()) {
            throw new LimeSurveyException("list_questions returned an invalid list for survey " + surveyId);
        }
        Map<Integer, Integer> questionNumbers = new HashMap<>();
        Set<Integer> numbers = new HashSet<>();
        for (JsonNode question : questions) {
            int id = PopulateSurveys.positiveId(question.get("qid"), "question ID");
            int parent = PopulateSurveys.nonNegativeId(question.get("parent_qid"), "question parent ID");
            String code = question.path("title").asText();
            if (parent != 0 || !"S".equals(question.path("type").asText()) || !code.matches("Q(?:[1-9]|10)")) {
                throw new LimeSurveyException("Survey " + surveyId + " has an unexpected question");
            }
            int number = Integer.parseInt(code.substring(1));
            if (questionNumbers.putIfAbsent(id, number) != null || !numbers.add(number)) {
                throw new LimeSurveyException("Survey " + surveyId + " has duplicate questions");
            }
        }
        if (questionNumbers.size() != 10) {
            throw new LimeSurveyException("Survey " + surveyId + " does not have the expected 10 questions");
        }

        JsonNode fieldmap = rpc.call("get_fieldmap", surveyId, null);
        if (!fieldmap.isObject()) {
            throw new LimeSurveyException("get_fieldmap returned an invalid map for survey " + surveyId);
        }
        String[] fields = new String[10];
        Set<String> seenFields = new HashSet<>();
        java.util.Iterator<Map.Entry<String, JsonNode>> entries = fieldmap.fields();
        while (entries.hasNext()) {
            Map.Entry<String, JsonNode> entry = entries.next();
            JsonNode field = entry.getValue();
            JsonNode qid = field.get("qid");
            if (qid == null || qid.asText().isEmpty() || "0".equals(qid.asText())) {
                continue;
            }
            int id = PopulateSurveys.positiveId(qid, "field question ID");
            Integer number = questionNumbers.get(id);
            JsonNode name = field.get("fieldname");
            if (number == null || name == null || !name.isTextual() || name.textValue().isEmpty()
                    || !entry.getKey().equals(name.textValue()) || fields[number - 1] != null
                    || !seenFields.add(name.textValue())) {
                throw new LimeSurveyException("Survey " + surveyId + " has an unexpected question field");
            }
            fields[number - 1] = name.textValue();
        }
        for (String field : fields) {
            if (field == null) {
                throw new LimeSurveyException("Survey " + surveyId + " is missing a question field");
            }
        }
        return List.of(fields);
    }
}
