package test_unitary;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.limesurvey.client.LimeSurveyClient;

import java.io.Console;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/** Manual diagnostic for a get_summary call with a probably-nonexistent survey ID. */
public final class GetSummaryRandomSurveyIdTest {
    private GetSummaryRandomSurveyIdTest() {
    }

    public static void main(String[] args) {
        if (args.length != 0) {
            System.err.println("Error: this diagnostic takes no arguments");
            System.exit(1);
        }
        try {
            run();
        } catch (Exception e) {
            System.err.println("Error: " + safeMessage(e));
            System.exit(1);
        }
    }

    private static void run() throws Exception {
        URI target = URI.create(requiredEnvironment("LIMESURVEY_URL"));
        String username = requiredEnvironment("LIMESURVEY_USERNAME");
        String password = passwordFromEnvironmentOrConsole();
        int originalSurveyId = 1;
        int randomSurveyId = ThreadLocalRandom.current().nextInt(1_000_000_000, Integer.MAX_VALUE);

        ForwardingProxy proxy = new ForwardingProxy(target, randomSurveyId);
        proxy.start();
        try {
            LimeSurveyClient client = LimeSurveyClient.connect(proxy.endpoint(), username, password);
            Throwable clientFailure = null;
            try {
                client.getSummary(originalSurveyId, "all");
            } catch (IOException | InterruptedException | RuntimeException e) {
                clientFailure = e;
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            } finally {
                try {
                    client.close();
                } catch (IOException | InterruptedException | RuntimeException cleanup) {
                    if (clientFailure == null) {
                        clientFailure = cleanup;
                    } else {
                        clientFailure.addSuppressed(cleanup);
                    }
                    if (cleanup instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                }
            }

            System.out.println("Original surveyId parameter: " + proxy.originalSurveyId());
            System.out.println("Substituted random surveyId parameter: " + randomSurveyId);
            System.out.println("Modified one get_summary request: " + proxy.modifiedRequest());
            System.out.println("LimeSurvey HTTP status: " + proxy.targetStatus());
            System.out.println("LimeSurvey response body: " + proxy.targetResponseBody());
            System.out.println("LimeSurvey response body bytes: " + proxy.targetResponseBytes());
            if (clientFailure == null) {
                System.out.println("Existing LimeSurveyClient result: no exception");
            } else {
                System.out.println("Existing LimeSurveyClient result: "
                        + clientFailure.getClass().getSimpleName() + ": " + safeMessage(clientFailure));
                for (Throwable suppressed : clientFailure.getSuppressed()) {
                    System.out.println("Cleanup result: " + suppressed.getClass().getSimpleName()
                            + ": " + safeMessage(suppressed));
                }
            }
            if (!proxy.modifiedRequest() || proxy.originalSurveyId() != originalSurveyId
                    || proxy.forwardedSurveyId() != randomSurveyId) {
                throw new IllegalStateException("The get_summary surveyId parameter was not substituted as required");
            }
        } finally {
            proxy.stop();
        }
    }

    private static String passwordFromEnvironmentOrConsole() {
        String password = System.getenv("LIMESURVEY_PASSWORD");
        if (password != null && !password.isEmpty()) {
            return password;
        }
        Console console = System.console();
        if (console == null) {
            throw new IllegalArgumentException(
                    "Set LIMESURVEY_PASSWORD or run in a terminal to enter it securely");
        }
        char[] entered = console.readPassword("LimeSurvey password: ");
        if (entered == null || entered.length == 0) {
            throw new IllegalArgumentException("Password is required");
        }
        password = new String(entered);
        Arrays.fill(entered, '\0');
        return password;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("Set " + name);
        }
        return value;
    }

    private static String safeMessage(Throwable e) {
        String message = e.getMessage();
        if (message == null || message.isEmpty()) {
            return "no message";
        }
        String password = System.getenv("LIMESURVEY_PASSWORD");
        String username = System.getenv("LIMESURVEY_USERNAME");
        if (password != null && !password.isEmpty()) {
            message = message.replace(password, "[redacted]");
        }
        if (username != null && !username.isEmpty()) {
            message = message.replace(username, "[redacted]");
        }
        return message;
    }

    private static final class ForwardingProxy {
        private final ObjectMapper json = new ObjectMapper();
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
        private final URI target;
        private final int randomSurveyId;
        private final AtomicBoolean modified = new AtomicBoolean();
        private volatile int originalSurveyId = -1;
        private volatile int forwardedSurveyId = -1;
        private volatile int targetStatus = -1;
        private volatile String targetResponseBody = "<not received>";
        private volatile int targetResponseBytes = -1;
        private HttpServer server;

        private ForwardingProxy(URI target, int randomSurveyId) {
            this.target = target;
            this.randomSurveyId = randomSurveyId;
        }

        private void start() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::forward);
            server.start();
        }

        private void stop() {
            if (server != null) {
                server.stop(0);
            }
        }

        private URI endpoint() {
            return URI.create("http://" + server.getAddress().getAddress().getHostAddress()
                    + ":" + server.getAddress().getPort() + "/remotecontrol");
        }

        private boolean modifiedRequest() {
            return modified.get();
        }

        private int originalSurveyId() {
            return originalSurveyId;
        }

        private int forwardedSurveyId() {
            return forwardedSurveyId;
        }

        private int targetStatus() {
            return targetStatus;
        }

        private String targetResponseBody() {
            return targetResponseBody;
        }

        private int targetResponseBytes() {
            return targetResponseBytes;
        }

        private void forward(HttpExchange exchange) throws IOException {
            try {
                byte[] body = exchange.getRequestBody().readAllBytes();
                JsonNode request = json.readTree(body);
                ObjectNode forwarded = ((ObjectNode) request).deepCopy();
                boolean substituted = false;
                if ("get_summary".equals(request.path("method").asText())
                        && modified.compareAndSet(false, true)) {
                    ArrayNode params = (ArrayNode) forwarded.get("params");
                    originalSurveyId = params.get(1).asInt();
                    params.set(1, randomSurveyId);
                    forwardedSurveyId = params.get(1).asInt();
                    substituted = true;
                }
                byte[] outbound = json.writeValueAsBytes(forwarded);
                HttpRequest httpRequest = HttpRequest.newBuilder(target)
                        .timeout(Duration.ofSeconds(60))
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(outbound))
                        .build();
                HttpResponse<byte[]> response;
                try {
                    response = http.send(httpRequest, HttpResponse.BodyHandlers.ofByteArray());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Forwarding was interrupted", e);
                }
                if (substituted) {
                    targetStatus = response.statusCode();
                    targetResponseBody = new String(response.body(), StandardCharsets.UTF_8);
                    targetResponseBytes = response.body().length;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                byte[] responseBody = response.body();
                if (responseBody.length == 0) {
                    exchange.sendResponseHeaders(response.statusCode(), -1);
                } else {
                    exchange.sendResponseHeaders(response.statusCode(), responseBody.length);
                    exchange.getResponseBody().write(responseBody);
                }
            } catch (Exception e) {
                String response = "{\"error\":\"proxy failure\"}";
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(502, bytes.length);
                exchange.getResponseBody().write(bytes);
            } finally {
                exchange.close();
            }
        }
    }
}
