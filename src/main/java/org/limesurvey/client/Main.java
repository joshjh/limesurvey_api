package org.limesurvey.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.limesurvey.client.db.DbConfig;
import org.limesurvey.client.db.ResultsRepository;

import java.io.Console;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Main {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Map<String, Set<String>> COMMANDS = Map.ofEntries(
            Map.entry("list-surveys", Set.of("user-filter", "survey-group")),
            Map.entry("survey-properties", Set.of("survey", "properties")),
            Map.entry("language-properties", Set.of("survey", "properties", "language")),
            Map.entry("fieldmap", Set.of("survey", "language")),
            Map.entry("list-groups", Set.of("survey", "language")),
            Map.entry("group-properties", Set.of("group", "properties", "language")),
            Map.entry("list-questions", Set.of("survey", "group", "language")),
            Map.entry("question-properties", Set.of("question", "properties", "language")),
            Map.entry("summary", Set.of("survey", "stat")),
            Map.entry("response-ids", Set.of("survey")),
            Map.entry("export-responses", Set.of("survey", "format", "language", "completion", "heading",
                    "response-type", "from", "to", "fields", "additional-options", "output")),
            Map.entry("export-responses-by-token", Set.of("survey", "format", "language", "completion", "heading",
                    "response-type", "fields", "output")),
            Map.entry("sync", Set.of()));

    private Main() {
    }

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + e.getMessage());
            for (Throwable suppressed : e.getSuppressed()) {
                System.err.println("Additionally, session cleanup failed: " + suppressed.getMessage());
            }
            System.exit(1);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Error: request interrupted");
            for (Throwable suppressed : e.getSuppressed()) {
                System.err.println("Additionally, session cleanup failed: " + suppressed.getMessage());
            }
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException, InterruptedException {
        if (args.length == 1 && "--help".equals(args[0])) {
            usage();
            return;
        }
        if (args.length == 0 || !COMMANDS.containsKey(args[0])) {
            throw new IllegalArgumentException("Expected a command; run with --help for usage");
        }
        String command = args[0];
        Map<String, String> flags = parseFlags(command, args);
        validateOptions(command, flags);
        DbConfig db = "sync".equals(command) ? DbConfig.fromEnvironment() : null;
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
        try (LimeSurveyClient client = LimeSurveyClient.connect(URI.create(url), username, password)) {
            JsonNode result = null;
            byte[] export = null;
            String language = flags.get("language");
            List<String> properties = csv(flags.get("properties"));
            switch (command) {
                case "sync":
                    syncAll(client, db);
                    return;
                case "list-surveys":
                    result = client.listSurveys(flags.get("user-filter"), optionalInt(flags, "survey-group"));
                    break;
                case "survey-properties":
                    result = client.getSurveyProperties(requiredInt(flags, "survey"), properties);
                    break;
                case "language-properties":
                    result = client.getLanguageProperties(requiredInt(flags, "survey"), properties, language);
                    break;
                case "fieldmap":
                    result = client.getFieldmap(requiredInt(flags, "survey"), language);
                    break;
                case "list-groups":
                    result = client.listGroups(requiredInt(flags, "survey"), language);
                    break;
                case "group-properties":
                    result = client.getGroupProperties(requiredInt(flags, "group"), properties, language);
                    break;
                case "list-questions":
                    result = client.listQuestions(requiredInt(flags, "survey"), optionalInt(flags, "group"), language);
                    break;
                case "question-properties":
                    result = client.getQuestionProperties(requiredInt(flags, "question"), properties, language);
                    break;
                case "summary":
                    result = client.getSummary(requiredInt(flags, "survey"), flags.get("stat"));
                    break;
                case "response-ids":
                    result = client.getResponseIds(requiredInt(flags, "survey"), requiredEnvironment("LIMESURVEY_TOKEN"));
                    break;
                case "export-responses":
                    export = client.exportResponses(requiredInt(flags, "survey"),
                            flags.getOrDefault("format", "json"), exportOptions(flags));
                    break;
                case "export-responses-by-token":
                    export = client.exportResponsesByToken(requiredInt(flags, "survey"),
                            flags.getOrDefault("format", "json"),
                            List.of(requiredEnvironment("LIMESURVEY_TOKEN")), exportOptions(flags));
                    break;
                default:
                    throw new IllegalArgumentException("Unknown command");
            }
            if (export != null) {
                if (flags.containsKey("output")) {
                    Files.write(Path.of(flags.get("output")), export);
                } else {
                    System.out.write(export);
                    System.out.flush();
                    if (System.out.checkError()) {
                        throw new IOException("Unable to write export to standard output");
                    }
                }
            } else {
                System.out.println(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result));
                if (System.out.checkError()) {
                    throw new IOException("Unable to write result to standard output");
                }
            }
        }
    }

    private static void syncAll(LimeSurveyClient client, DbConfig db) throws IOException, InterruptedException {
        try (ResultsRepository repository = new ResultsRepository(db)) {
            SurveySync.Result result = new SurveySync(client, repository).run();
            result.summaries.forEach(System.out::println);
            System.out.println("Run " + result.runId + ": " + result.surveysSynced + " of "
                    + result.surveysSeen + " surveys synced");
            if (!result.failures.isEmpty()) {
                throw new IOException("Sync incomplete: " + String.join("; ", result.failures));
            }
        } catch (SQLException e) {
            throw new IOException("Database error (SQLState " + e.getSQLState()
                    + "); check PG_URL, PG_USER and PG_PASSWORD " + e.getMessage());
        }
    }

    private static Map<String, String> parseFlags(String command, String[] args) {
        Map<String, String> flags = new HashMap<>();
        Set<String> allowed = COMMANDS.get(command);
        for (int i = 1; i < args.length; i += 2) {
            if (!args[i].startsWith("--") || args[i].length() == 2 || i + 1 >= args.length) {
                throw new IllegalArgumentException("Options must be specified as --name value");
            }
            String key = args[i].substring(2);
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException("Unknown option --" + key + " for " + command);
            }
            if (args[i + 1].isEmpty() || args[i + 1].startsWith("--") || flags.putIfAbsent(key, args[i + 1]) != null) {
                throw new IllegalArgumentException("Missing or repeated option --" + key);
            }
        }
        return flags;
    }

    private static void validateOptions(String command, Map<String, String> flags) throws IOException {
        Set<String> needsSurvey = new HashSet<>(COMMANDS.keySet());
        needsSurvey.removeAll(Set.of("list-surveys", "group-properties", "question-properties", "sync"));
        if (needsSurvey.contains(command)) {
            requiredInt(flags, "survey");
        }
        if ("group-properties".equals(command)) {
            requiredInt(flags, "group");
        }
        if ("question-properties".equals(command)) {
            requiredInt(flags, "question");
        }
        for (String name : List.of("survey-group", "group", "from", "to")) {
            optionalInt(flags, name);
        }
        csv(flags.get("properties"));
        csv(flags.get("fields"));
        if (command.startsWith("export-")) {
            exportOptions(flags);
        }
        if (command.equals("response-ids") || command.equals("export-responses-by-token")) {
            requiredEnvironment("LIMESURVEY_TOKEN");
        }
    }

    private static ExportOptions exportOptions(Map<String, String> flags) throws IOException {
        ExportOptions options = new ExportOptions();
        options.language = flags.get("language");
        options.completionStatus = flags.getOrDefault("completion", "all");
        options.headingType = flags.getOrDefault("heading", "code");
        options.responseType = flags.getOrDefault("response-type", "short");
        options.fromResponseId = optionalInt(flags, "from");
        options.toResponseId = optionalInt(flags, "to");
        options.fields = csv(flags.get("fields"));
        if (flags.containsKey("additional-options")) {
            options.additionalOptions = JSON.readValue(flags.get("additional-options"),
                    new TypeReference<Map<String, Object>>() { });
            if (options.additionalOptions == null) {
                throw new IllegalArgumentException("--additional-options must be a JSON object");
            }
        }
        return options;
    }

    private static int requiredInt(Map<String, String> flags, String name) {
        Integer value = optionalInt(flags, name);
        if (value == null) {
            throw new IllegalArgumentException("--" + name + " is required");
        }
        return value;
    }

    private static Integer optionalInt(Map<String, String> flags, String name) {
        if (!flags.containsKey(name)) {
            return null;
        }
        try {
            int value = Integer.parseInt(flags.get(name));
            if (value <= 0) {
                throw new NumberFormatException();
            }
            return value;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("--" + name + " must be a positive integer");
        }
    }

    private static List<String> csv(String value) {
        if (value == null) {
            return null;
        }
        List<String> values = new ArrayList<>();
        for (String item : value.split(",", -1)) {
            if (item.trim().isEmpty()) {
                throw new IllegalArgumentException("Comma-separated values must not contain empty items");
            }
            values.add(item.trim());
        }
        return values;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            if (name.equals("LIMESURVEY_URL")) {
                return "http://localhost:8080/index.php/admin/remotecontrol";
            }
            throw new IllegalArgumentException("Set " + name);
        }
        return value;
    }

    private static void usage() {
        System.out.println("Usage: java -jar limesurvey-client-1.0.0.jar COMMAND [--option value ...]");
        System.out.println("Set LIMESURVEY_URL and LIMESURVEY_USERNAME; set LIMESURVEY_PASSWORD or enter it at the prompt.");
        System.out.println("For response-ids and export-responses-by-token, set LIMESURVEY_TOKEN.");
        System.out.println("For sync, also set PG_URL, PG_USER and PG_PASSWORD (or enter it at the prompt).");
        System.out.println("Commands and supported options:");
        COMMANDS.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry ->
                System.out.println("  " + entry.getKey() + "  " + String.join(", ", new java.util.TreeSet<>(entry.getValue()))));
        System.out.println("See README.md for required IDs, defaults, examples and output details.");
    }
}
