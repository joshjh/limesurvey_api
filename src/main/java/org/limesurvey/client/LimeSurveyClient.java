package org.limesurvey.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

/** Read-only LimeSurvey RemoteControl client with an owned session. */
public final class LimeSurveyClient implements AutoCloseable {
    private final URI endpoint;
    private final HttpClient http;
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicLong nextId = new AtomicLong();
    private String sessionKey;

    private LimeSurveyClient(URI endpoint) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        if (!"http".equalsIgnoreCase(endpoint.getScheme()) && !"https".equalsIgnoreCase(endpoint.getScheme())) {
            throw new IllegalArgumentException("Endpoint must use HTTP or HTTPS");
        }
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Endpoint must have a host and must not contain credentials or a fragment");
        }
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    }

    public static LimeSurveyClient connect(URI endpoint, String username, String password)
            throws IOException, InterruptedException {
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(password, "password");
        if (username.isEmpty() || password.isEmpty()) {
            throw new IllegalArgumentException("Username and password must not be empty");
        }
        LimeSurveyClient client = new LimeSurveyClient(endpoint);
        JsonNode key = client.rpc("get_session_key", Arrays.asList(username, password));
        if (!key.isTextual() || key.textValue().isEmpty()) {
            throw new LimeSurveyException("get_session_key returned no valid session key");
        }
        client.sessionKey = key.textValue();
        return client;
    }

    public JsonNode listSurveys(String username, Integer surveyGroupId) throws IOException, InterruptedException {
        return call("list_surveys", username, surveyGroupId);
    }

    public JsonNode getSurveyProperties(int surveyId, List<String> properties) throws IOException, InterruptedException {
        return call("get_survey_properties", surveyId, properties);
    }

    public JsonNode getLanguageProperties(int surveyId, List<String> properties, String language)
            throws IOException, InterruptedException {
        return call("get_language_properties", surveyId, properties, language);
    }

    public JsonNode getFieldmap(int surveyId, String language) throws IOException, InterruptedException {
        return call("get_fieldmap", surveyId, language);
    }

    public JsonNode listGroups(int surveyId, String language) throws IOException, InterruptedException {
        return call("list_groups", surveyId, language);
    }

    public JsonNode getGroupProperties(int groupId, List<String> properties, String language)
            throws IOException, InterruptedException {
        return call("get_group_properties", groupId, properties, language);
    }

    public JsonNode listQuestions(int surveyId, Integer groupId, String language)
            throws IOException, InterruptedException {
        return call("list_questions", surveyId, groupId, language);
    }

    public JsonNode getQuestionProperties(int questionId, List<String> properties, String language)
            throws IOException, InterruptedException {
        return call("get_question_properties", questionId, properties, language);
    }

    public JsonNode getSummary(int surveyId, String statistic) throws IOException, InterruptedException {
        return call("get_summary", surveyId, statistic == null ? "all" : statistic);
    }

    public JsonNode getResponseIds(int surveyId, String token) throws IOException, InterruptedException {
        return call("get_response_ids", surveyId, Objects.requireNonNull(token, "token"));
    }

    public byte[] exportResponses(int surveyId, String format, ExportOptions options)
            throws IOException, InterruptedException {
        Objects.requireNonNull(options, "options");
        return decodeExport("export_responses", call("export_responses", surveyId, requiredFormat(format),
                options.language, options.completionStatus, options.headingType, options.responseType,
                options.fromResponseId, options.toResponseId, options.fields, options.additionalOptions));
    }

    public byte[] exportResponsesByToken(int surveyId, String format, List<String> tokens, ExportOptions options)
            throws IOException, InterruptedException {
        Objects.requireNonNull(tokens, "tokens");
        Objects.requireNonNull(options, "options");
        if (tokens.isEmpty() || tokens.stream().anyMatch(token -> token == null || token.isEmpty())) {
            throw new IllegalArgumentException("At least one non-empty token is required");
        }
        if (options.fromResponseId != null || options.toResponseId != null || options.additionalOptions != null) {
            throw new IllegalArgumentException("Response ID bounds and additional options are not supported for token exports");
        }
        return decodeExport("export_responses_by_token", call("export_responses_by_token", surveyId,
                requiredFormat(format), tokens, options.language, options.completionStatus, options.headingType,
                options.responseType, options.fields));
    }

    private static String requiredFormat(String format) {
        if (format == null || format.isEmpty()) {
            throw new IllegalArgumentException("Export format must not be empty");
        }
        return format;
    }

    private static byte[] decodeExport(String method, JsonNode result) throws LimeSurveyException {
        if (!result.isTextual()) {
            throw new LimeSurveyException(method + " returned an invalid export");
        }
        try {
            return Base64.getDecoder().decode(result.textValue());
        } catch (IllegalArgumentException e) {
            throw new LimeSurveyException(method + " returned invalid base64 data", e);
        }
    }

    private JsonNode call(String method, Object... args) throws IOException, InterruptedException {
        if (sessionKey == null) {
            throw new IllegalStateException("Session is closed");
        }
        List<Object> params = new ArrayList<>();
        params.add(sessionKey);
        params.addAll(Arrays.asList(args));
        return rpc(method, params);
    }

    private JsonNode rpc(String method, List<?> params) throws IOException, InterruptedException {
        long id = nextId.incrementAndGet();
        ObjectNode request = json.createObjectNode();
        request.put("method", method);
        request.set("params", json.valueToTree(params));
        request.put("id", id);
        HttpRequest httpRequest = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(request)))
                .build();
        HttpResponse<String> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new LimeSurveyException(method + " failed with HTTP status " + response.statusCode());
        }
        JsonNode body;
        try {
            body = json.readTree(response.body());
        } catch (IOException e) {
            throw new LimeSurveyException(method + " returned malformed JSON", e);
        }
        if (body == null || !body.isObject() || !body.has("id")
                || !body.get("id").isIntegralNumber() || body.get("id").longValue() != id) {
            throw new LimeSurveyException(method + " returned an invalid JSON-RPC response or request ID");
        }
        JsonNode error = body.get("error");
        if (error != null && !error.isNull()) {
            String code = error.has("code") ? error.get("code").asText() : "unknown";
            String message = error.has("message") ? error.get("message").asText() : "no message";
            throw new LimeSurveyException(method + " returned JSON-RPC error " + redact(code, method, params) + ": "
                    + redact(message, method, params));
        }
        JsonNode result = body.get("result");
        if (result == null || result.isNull()) {
            throw new LimeSurveyException(method + " returned no result");
        }
        if (result.isObject() && result.has("status") && (result.has("error_code") || result.size() == 1)) {
            String code = result.has("error_code") ? result.get("error_code").asText() : null;
            throw new LimeSurveyException(method + " failed: "
                    + redact(result.get("status").asText(), method, params)
                    + (code == null ? "" : " (" + redact(code, method, params) + ")"), code);
        }
        return result;
    }

    private static String redact(String text, String method, List<?> params) {
        List<Object> secrets = new ArrayList<>();
        if ("get_session_key".equals(method)) {
            secrets.add(params.get(1));
        } else {
            secrets.add(params.get(0));
            if ("get_response_ids".equals(method)) {
                secrets.add(params.get(2));
            } else if ("export_responses_by_token".equals(method)) {
                secrets.addAll((List<?>) params.get(3));
            }
        }
        for (Object secret : secrets) {
            if (secret instanceof String && !((String) secret).isEmpty()) {
                text = text.replace((String) secret, "[redacted]");
            }
        }
        return text;
    }

    @Override
    public void close() throws IOException, InterruptedException {
        if (sessionKey != null) {
            try {
                JsonNode result = call("release_session_key");
                if (!result.isTextual() || !"OK".equals(result.textValue())) {
                    throw new LimeSurveyException("release_session_key returned an unexpected result");
                }
            } finally {
                sessionKey = null;
            }
        }
    }
}
