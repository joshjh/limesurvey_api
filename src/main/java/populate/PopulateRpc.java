package populate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.limesurvey.client.LimeSurveyException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

final class PopulateRpc implements AutoCloseable {
    private final URI endpoint;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper json = new ObjectMapper();
    private long nextId;
    private String sessionKey;

    private PopulateRpc(URI endpoint) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        if ((!"http".equalsIgnoreCase(endpoint.getScheme()) && !"https".equalsIgnoreCase(endpoint.getScheme()))
                || endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Endpoint must use HTTP or HTTPS, have a host, and contain no credentials or fragment");
        }
    }

    static PopulateRpc connect(URI endpoint, String username, String password)
            throws IOException, InterruptedException {
        if (username == null || username.isEmpty() || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Username and password must not be empty");
        }
        PopulateRpc client = new PopulateRpc(endpoint);
        JsonNode key = client.rpc("get_session_key", Arrays.asList(username, password));
        if (!key.isTextual() || key.textValue().isEmpty()) {
            throw new LimeSurveyException("get_session_key returned no valid session key");
        }
        client.sessionKey = key.textValue();
        return client;
    }

    JsonNode call(String method, Object... args) throws IOException, InterruptedException {
        if (sessionKey == null) {
            throw new IllegalStateException("Session is closed");
        }
        List<Object> params = new ArrayList<>();
        params.add(sessionKey);
        params.addAll(Arrays.asList(args));
        return rpc(method, params);
    }

    private JsonNode rpc(String method, List<?> params) throws IOException, InterruptedException {
        long id = ++nextId;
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
        if (body == null || !body.isObject() || !body.path("id").isIntegralNumber()
                || body.path("id").longValue() != id) {
            throw new LimeSurveyException(method + " returned an invalid JSON-RPC response or request ID");
        }
        if (body.hasNonNull("error")) {
            throw new LimeSurveyException(method + " returned a JSON-RPC error");
        }
        JsonNode result = body.get("result");
        if (result == null || result.isNull()) {
            throw new LimeSurveyException(method + " returned no result");
        }
        if (result.isObject() && (result.has("error_code")
                || (result.size() == 1 && result.has("status") && !"OK".equals(result.path("status").asText())))) {
            String code = result.path("error_code").asText();
            if (!code.matches("ERR_[A-Z0-9_]+")) {
                code = null;
            }
            throw new LimeSurveyException(method + " failed" + (code == null ? "" : " (" + code + ")"), code);
        }
        return result;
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
