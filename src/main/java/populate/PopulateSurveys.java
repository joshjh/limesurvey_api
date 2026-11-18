package populate;

import com.fasterxml.jackson.databind.JsonNode;
import org.limesurvey.client.LimeSurveyException;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import java.io.Console;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Standalone tool; it is not part of the read-only CLI. */
public final class PopulateSurveys {
    private PopulateSurveys() {
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + describe(e));
            reportSuppressed(e);
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Error: request interrupted");
            reportSuppressed(e);
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException, InterruptedException {
        try (PopulateRpc rpc = connect(args)) {
            populate(rpc);
        }
    }

    static PopulateRpc connect(String[] args) throws IOException, InterruptedException {
        if (args.length != 0) {
            throw new IllegalArgumentException("This tool takes no arguments");
        }
        String url = requiredEnvironment("LIMESURVEY_URL");
        String username = requiredEnvironment("LIMESURVEY_USERNAME");
        String password = System.getenv("LIMESURVEY_PASSWORD");
        if (password == null || password.isEmpty()) {
            Console console = System.console();
            if (console == null) {
                throw new IllegalArgumentException("Set LIMESURVEY_PASSWORD or run in a terminal to enter it securely");
            }
            char[] entered = console.readPassword("LimeSurvey password: ");
            if (entered == null || entered.length == 0) {
                throw new IllegalArgumentException("Password is required");
            }
            password = new String(entered);
            Arrays.fill(entered, '\0');
        }
        URI endpoint;
        try {
            endpoint = URI.create(url);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid LimeSurvey URL");
        }
        return PopulateRpc.connect(endpoint, username, password);
    }

    private static void populate(PopulateRpc rpc) throws IOException, InterruptedException {
        List<Integer> created = new ArrayList<>();
        Set<Integer> existing = existingSurveyIds(rpc);
        boolean importPending = false;
        try {
            for (int survey = 1; survey <= 5; survey++) {
                String title = "Sample Population Survey " + survey;
                String data = Base64.getEncoder().encodeToString(surveyXml(title).getBytes(StandardCharsets.UTF_8));
                importPending = true;
                JsonNode result = rpc.call("import_survey", data, "lss", title, null);
                int id = positiveId(result, "import_survey");
                if (created.contains(id) || existing.contains(id)) {
                    throw new LimeSurveyException("import_survey returned an existing or duplicate survey ID");
                }
                created.add(id);
                importPending = false;
                System.out.println("Created survey " + id + ": " + title);
                if (System.out.checkError()) {
                    throw new IOException("Unable to write survey IDs to standard output");
                }
                verifyQuestions(rpc, id);
                JsonNode activation = rpc.call("activate_survey", id, List.of());
                if (!activation.isArray() && !activation.isObject()) {
                    throw new LimeSurveyException("activate_survey returned an invalid result");
                }
                JsonNode properties = rpc.call("get_survey_properties", id, List.of("active"));
                if (!properties.isObject() || !"Y".equals(properties.path("active").asText())) {
                    throw new LimeSurveyException("Survey " + id + " is not confirmed active");
                }
                verifyQuestions(rpc, id);
                System.out.println("Verified survey " + id + ": active, 10 questions");
                if (System.out.checkError()) {
                    throw new IOException("Unable to write verification to standard output");
                }
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (importPending) {
                System.err.println("An import outcome is unknown; check LimeSurvey for an unreported survey before rerunning.");
            }
            boolean cleanupInterrupted = false;
            for (int i = created.size() - 1; i >= 0; i--) {
                int id = created.get(i);
                try {
                    JsonNode deleted = rpc.call("delete_survey", id);
                    if (!deleted.isObject() || !"OK".equals(deleted.path("status").asText())) {
                        throw new LimeSurveyException("delete_survey returned an unexpected result");
                    }
                    System.err.println("Deleted created survey " + id);
                } catch (IOException | InterruptedException | RuntimeException cleanup) {
                    System.err.println("Cleanup failed or is uncertain for survey " + id + ": " + describe(cleanup));
                    e.addSuppressed(cleanup);
                    cleanupInterrupted |= cleanup instanceof InterruptedException;
                }
            }
            if (cleanupInterrupted && !(e instanceof InterruptedException)) {
                Thread.currentThread().interrupt();
            }
            throw e;
        }
    }

    private static Set<Integer> existingSurveyIds(PopulateRpc rpc) throws IOException, InterruptedException {
        JsonNode surveys;
        try {
            surveys = rpc.call("list_surveys", null, null);
        } catch (LimeSurveyException e) {
            if ("ERR_NO_DATA".equals(e.getErrorCode())) {
                return Set.of();
            }
            throw e;
        }
        if (!surveys.isArray()) {
            throw new LimeSurveyException("list_surveys returned an invalid list");
        }
        Set<Integer> ids = new HashSet<>();
        for (JsonNode survey : surveys) {
            int id = positiveId(survey.get("sid"), "survey ID");
            if (!ids.add(id)) {
                throw new LimeSurveyException("list_surveys returned duplicate survey IDs");
            }
        }
        return ids;
    }

    private static void verifyQuestions(PopulateRpc rpc, int surveyId) throws IOException, InterruptedException {
        JsonNode questions = rpc.call("list_questions", surveyId, null, null);
        if (!questions.isArray()) {
            throw new LimeSurveyException("list_questions returned an invalid list for survey " + surveyId);
        }
        Set<Integer> ids = new HashSet<>();
        int topLevel = 0;
        for (JsonNode question : questions) {
            int id = positiveId(question.get("qid"), "question ID");
            if (!ids.add(id)) {
                throw new LimeSurveyException("Survey " + surveyId + " has duplicate question IDs");
            }
            int parent = nonNegativeId(question.get("parent_qid"), "question parent ID");
            if (parent == 0) {
                topLevel++;
            }
        }
        if (topLevel != 10) {
            throw new LimeSurveyException("Survey " + surveyId + " has " + topLevel + " top-level questions, expected 10");
        }
    }

    static int positiveId(JsonNode node, String name) throws LimeSurveyException {
        int value = nonNegativeId(node, name);
        if (value == 0) {
            throw new LimeSurveyException("Invalid " + name);
        }
        return value;
    }

    static int nonNegativeId(JsonNode node, String name) throws LimeSurveyException {
        if (node == null || (!node.isIntegralNumber() && !node.isTextual())) {
            throw new LimeSurveyException("Invalid " + name);
        }
        try {
            int value = Integer.parseInt(node.asText());
            if (value >= 0) {
                return value;
            }
        } catch (NumberFormatException e) {
            throw new LimeSurveyException("Invalid " + name);
        }
        throw new LimeSurveyException("Invalid " + name);
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            /* default some environmental vars for ease of testing */
            if (name.equals("LIMESURVEY_URL"))
                return "http://localhost:8080/index.php/admin/remotecontrol";
            if (name.equals("LIMESURVEY_USERNAME"))
                return "admin";
            throw new IllegalArgumentException("Set " + name);
        }
        return value;
    }

    static String describe(Throwable error) {
        if (error instanceof LimeSurveyException || error instanceof IllegalArgumentException) {
            return error.getMessage();
        }
        return error instanceof InterruptedException ? "request interrupted" : error.getClass().getSimpleName();
    }

    static void reportSuppressed(Throwable error) {
        for (Throwable suppressed : error.getSuppressed()) {
            System.err.println("Additional failure: " + describe(suppressed));
        }
    }

    private static String surveyXml(String title) throws IOException {
        try {
            StringWriter output = new StringWriter();
            XMLStreamWriter xml = XMLOutputFactory.newFactory().createXMLStreamWriter(output);
            xml.writeStartDocument("UTF-8", "1.0");
            xml.writeStartElement("document");
            element(xml, "LimeSurveyDocType", "Survey");
            element(xml, "DBVersion", "718");
            xml.writeStartElement("languages");
            element(xml, "language", "en");
            xml.writeEndElement();

            section(xml, "groups", List.of(row("gid", "1", "sid", "1", "group_order", "0",
                    "randomization_group", "", "grelevance", "1")));
            section(xml, "group_l10ns", List.of(row("id", "1", "gid", "1", "group_name", "Questions",
                    "description", "", "language", "en", "sid", "1", "group_order", "0",
                    "randomization_group", "", "grelevance", "1")));
            List<Map<String, String>> questions = new ArrayList<>();
            List<Map<String, String>> translations = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                String id = Integer.toString(i);
                questions.add(row("qid", id, "parent_qid", "0", "sid", "1", "gid", "1",
                        "type", "S", "title", "Q" + id, "other", "N", "mandatory", "N",
                        "encrypted", "N", "question_order", Integer.toString(i - 1), "scale_id", "0",
                        "same_default", "0", "relevance", "1", "question_theme_name", "shortfreetext",
                        "same_script", "0"));
                translations.add(row("id", id, "qid", id, "question", "Sample question " + id + "?",
                        "help", "", "script", "", "language", "en"));
            }
            section(xml, "questions", questions);
            section(xml, "question_l10ns", translations);
            section(xml, "surveys", List.of(row("sid", "1", "gsid", "1", "admin", "", "adminemail", "",
                    "anonymized", "N", "format", "G", "savetimings", "N", "template", "fruity_twentythree",
                    "language", "en", "additional_languages", "", "datestamp", "N", "usecookie", "N",
                    "allowregister", "N", "allowsave", "Y", "autonumber_start", "0", "autoredirect", "N",
                    "allowprev", "Y", "printanswers", "N", "ipaddr", "N", "ipanonymize", "N", "refurl", "N",
                    "savequotaexit", "N", "showsurveypolicynotice", "0", "showregisterpolicy", "I",
                    "showtokenpolicy", "I", "publicstatistics", "N", "publicgraphs", "N", "listpublic", "N",
                    "htmlemail", "Y", "sendconfirmation", "Y", "tokenanswerspersistence", "N", "assessments", "N",
                    "usecaptcha", "N", "usetokens", "N", "tokenlength", "15", "showxquestions", "Y",
                    "showgroupinfo", "B", "shownoanswer", "Y", "preselectnoanswer", "I", "showqnumcode", "X",
                    "bounceprocessing", "N", "showwelcome", "Y", "showprogress", "Y", "questionindex", "0",
                    "navigationdelay", "0", "alloweditaftercompletion", "N", "tokenencryptionoptions", "",
                    "access_mode", "O")));
            section(xml, "surveys_languagesettings", List.of(row("surveyls_survey_id", "1",
                    "surveyls_language", "en", "surveyls_title", title, "surveyls_description", "",
                    "surveyls_welcometext", "", "surveyls_endtext", "", "surveyls_dateformat", "1",
                    "surveyls_numberformat", "0")));
            xml.writeEndElement();
            xml.writeEndDocument();
            xml.close();
            return output.toString();
        } catch (XMLStreamException e) {
            throw new IOException("Unable to generate survey XML", e);
        }
    }

    private static Map<String, String> row(String... values) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < values.length; i += 2) {
            result.put(values[i], values[i + 1]);
        }
        return result;
    }

    private static void section(XMLStreamWriter xml, String name, List<Map<String, String>> rows)
            throws XMLStreamException {
        xml.writeStartElement(name);
        xml.writeStartElement("fields");
        for (String field : rows.get(0).keySet()) {
            element(xml, "fieldname", field);
        }
        xml.writeEndElement();
        xml.writeStartElement("rows");
        for (Map<String, String> row : rows) {
            xml.writeStartElement("row");
            for (Map.Entry<String, String> field : row.entrySet()) {
                element(xml, field.getKey(), field.getValue());
            }
            xml.writeEndElement();
        }
        xml.writeEndElement();
        xml.writeEndElement();
    }

    private static void element(XMLStreamWriter xml, String name, String value) throws XMLStreamException {
        xml.writeStartElement(name);
        xml.writeCharacters(value);
        xml.writeEndElement();
    }
}
