package dev.codespire.revieweval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.llmcatalog.CatalogApiDialect;
import dev.codespire.llmcatalog.CatalogModel;
import dev.codespire.worker.adapters.ReplayLlmClients;
import dev.codespire.worker.adapters.WorkerLlmProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The reasoning effort set in the environment reaches the request the replay sends, and the effort the result files
 * record is that one. Through the replay's own steps (settings, credential, client) against a local HTTP stub, so a
 * step that dropped the setting would send the catalog's effort and fail here.
 */
class ReplayEffortRequestTest {

    /** An OpenAI chat completion, as small as LangChain4j reads it. */
    private static final String ANSWER = "{\"id\":\"TEST\",\"object\":\"chat.completion\",\"created\":0,"
            + "\"model\":\"TEST-model\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
            + "\"content\":\"TEST\"},\"finish_reason\":\"stop\"}],"
            + "\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":1,\"total_tokens\":2}}";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final AtomicReference<String> body = new AtomicReference<>();
    private HttpServer server;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::answer);
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private void answer(HttpExchange exchange) throws IOException {
        body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        byte[] out = ANSWER.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, out.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }

    @Test
    void theEnvironmentsEffortIsSentInPlaceOfTheCatalogsAndRecorded() throws IOException {
        Map<String, String> env = new HashMap<>();
        env.put("REVIEW_EVAL_TAG", "TEST-effort");
        env.put("REVIEW_EVAL_DEPTH", "economy");
        env.put("REVIEW_EVAL_PROVIDER_TYPE", "openai");
        env.put("REVIEW_EVAL_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        env.put("REVIEW_EVAL_MODEL", "TEST-model");
        env.put("REVIEW_EVAL_PR_DIR", "TEST-prs");
        env.put("REVIEW_EVAL_REASONING_EFFORT", "high");
        EvalOptions options = EvalOptions.from(env);
        CatalogModel entry = new CatalogModel("TEST-model", "openai", "TEST model", List.of(), null, 1_000_000L, null,
                null, new CatalogApiDialect(CatalogApiDialect.OutputTokenParam.MAX_COMPLETION_TOKENS, true, "low"),
                null, null);

        WorkerLlmProvider.LlmClient client = ReplayLlmClients.clientFor(ReplayCredential.of(options, entry,
                "TEST-key"));
        client.provider().complete(new Prompt("TEST system", "TEST user"), client.params()).toCompletableFuture()
                .join();

        assertNotNull(body.get(), "the stub received no request");
        JsonNode request = MAPPER.readTree(body.get());
        assertEquals("high", request.path("reasoning_effort").asText(), body.get());
        assertEquals("high", ReplayCredential.sentEffort(options, entry), "the files record the effort sent");
    }
}
