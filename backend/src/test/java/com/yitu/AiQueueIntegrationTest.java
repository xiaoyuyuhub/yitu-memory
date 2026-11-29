package com.yitu;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.CookieManager;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "yitu.auth.initial-username=queue-user", "yitu.auth.initial-password=queue-test-only",
        "spring.ai.model.chat=deepseek", "spring.ai.deepseek.api-key=test-fixture-only",
        "spring.http.clients.imperative.factory=jdk", "spring.ai.deepseek.chat.model=deepseek-flash",
        "spring.http.clients.read-timeout=15s", "spring.ai.retry.max-attempts=1",
})
class AiQueueIntegrationTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17.10-alpine");
    private static final ConcurrentHashMap<String, Block> BLOCKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, AtomicInteger> CALLS = new ConcurrentHashMap<>();
    private static final java.util.concurrent.ExecutorService PROVIDER_POOL = Executors.newVirtualThreadPerTaskExecutor();
    private static HttpServer provider;

    @TempDir
    static Path media;

    @LocalServerPort
    int port;

    @Autowired
    javax.sql.DataSource db;

    @DynamicPropertySource
    static void fixtures(DynamicPropertyRegistry registry) throws IOException {
        POSTGRES.start();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.setExecutor(PROVIDER_POOL);
        provider.createContext("/chat/completions", AiQueueIntegrationTest::reply);
        provider.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.ai.deepseek.base-url", () -> "http://127.0.0.1:" + provider.getAddress().getPort());
        registry.add("yitu.assets.dir", () -> media.toString());
    }

    @AfterAll
    static void stopProvider() {
        if (provider != null) provider.stop(0);
        PROVIDER_POOL.close();
    }

    @Test
    void expiredLeaseCannotPublishWhileBothWorkerSlotsAreOccupied() throws Exception {
        Client client = login();
        var expired = new Block();
        var occupied = new Block();
        BLOCKS.put("expire-while-waiting", expired);
        BLOCKS.put("hold-other-slot", occupied);
        String sourceId = create(client, "expire-while-waiting");
        String targetId = create(client, "hold-other-slot");
        String expiredJob = start(client, sourceId, UUID.randomUUID(), 202).path("id").asText();
        String otherJob = start(client, targetId, UUID.randomUUID(), 202).path("id").asText();
        try {
            assertThat(expired.entered.await(6, TimeUnit.SECONDS)).isTrue();
            assertThat(occupied.entered.await(6, TimeUnit.SECONDS)).isTrue();
            JdbcClient sql = JdbcClient.create(db);
            assertThat(sql.sql("""
                    UPDATE ai_job SET lease_until=clock_timestamp()-interval '1 second', attempt_in_cycle=3 WHERE id=?
                    """).param(UUID.fromString(expiredJob)).update()).isEqualTo(1);
            // 此时两个 Worker 都在外部调用，回收线程没有槽位；旧租约必须在写回处失效。
            assertThat(get(client, "ai-jobs/" + expiredJob).path("status").asText()).isEqualTo("RUNNING");
            expired.release.countDown();
            JsonNode result = terminal(client, expiredJob);
            assertThat(result.path("status").asText()).isEqualTo("FAILED");
            assertThat(result.path("errorCode").asText()).isEqualTo("LEASE_EXPIRED");
            assertThat(sql.sql("SELECT count(*) FROM note_draft WHERE note_id=?")
                    .param(UUID.fromString(sourceId)).query(Integer.class).single()).isZero();
        } finally {
            expired.release.countDown();
            occupied.release.countDown();
        }
        assertThat(terminal(client, otherJob).path("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void eightConcurrentStartsShareOneProviderCallAndManualEditWins() throws Exception {
        Client client = login();
        String id = create(client, "manual-edit-wins");
        String jobPath = "notes/" + id;
        JsonNode draft = data(send(client, "POST", jobPath + "/manual-draft", null, null), 200);
        var network = new Block();
        BLOCKS.put("manual-edit-wins", network);
        UUID key = UUID.randomUUID();
        String job;
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = new java.util.ArrayList<java.util.concurrent.Future<JsonNode>>();
            for (int index = 0; index < 8; index++) requests.add(threads.submit(() -> start(client, id, key, 202)));
            job = requests.getFirst().get().path("id").asText();
            for (var copy : requests) assertThat(copy.get().path("id").asText()).isEqualTo(job);
            assertThat(network.entered.await(6, TimeUnit.SECONDS)).isTrue();
            start(client, id, UUID.randomUUID(), 409);
            String draftPath = "drafts/" + draft.path("id").asText();
            data(send(client, "PUT", draftPath, """
                    {"version":"%s","content":{"title":"人工修改","category":"测试","memoryType":"CONCEPT",
                    "question":"我自己的问题","answer":"我自己的答案"}}
                    """.formatted(draft.path("version").asText()), null), 200);
            network.release.countDown();
            JsonNode failed = terminal(client, job);
            assertThat(failed.path("status").asText()).isEqualTo("FAILED");
            assertThat(failed.path("errorCode").asText()).isEqualTo("SOURCE_CHANGED");
            assertThat(get(client, draftPath).path("question").asText()).isEqualTo("我自己的问题");
        } finally {
            network.release.countDown();
        }
        assertThat(CALLS.get("manual-edit-wins").get()).isEqualTo(1);
    }

    @Test
    void blankAndTruncatedRepliesFailWithoutDraftAndRateLimitRetriesOnce() throws Exception {
        Client client = login();
        for (String mode : new String[]{"blank-output", "truncated-output"}) {
            String source = create(client, mode);
            String job = start(client, source, UUID.randomUUID(), 202).path("id").asText();
            JsonNode failed = terminal(client, job);
            assertThat(failed.path("status").asText()).isEqualTo("FAILED");
            assertThat(failed.path("attempt").asInt()).isEqualTo(1);
            assertThat(failed.path("resultDraftId").isNull()).isTrue();
            assertThat(CALLS.get(mode).get()).isEqualTo(1);
        }
        String source = create(client, "limit-once");
        String job = start(client, source, UUID.randomUUID(), 202).path("id").asText();
        JsonNode done = terminal(client, job);
        assertThat(done.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(done.path("attempt").asInt()).isEqualTo(2);
        assertThat(CALLS.get("limit-once").get()).isEqualTo(2);
    }

    @Test
    void distinguishesConfiguredCapabilityAndProviderRejection() throws Exception {
        Client client = login();
        assertThat(get(client, "ai/status").path("reason").asText()).isEqualTo("READY");
        String source = create(client, "provider-denied");
        String job = start(client, source, UUID.randomUUID(), 202).path("id").asText();
        var failed = terminal(client, job);
        assertThat(failed.path("errorCode").asText()).isEqualTo("MODEL_AUTH");
        assertThat(failed.path("message").asText()).contains("模型服务拒绝授权");
        assertThat(CALLS.get("provider-denied").get()).isEqualTo(1);
        var current = get(client, "settings");
        var changed = (tools.jackson.databind.node.ObjectNode) current.deepCopy();
        changed.put("aiEnabled", false);
        data(send(client, "PUT", "settings", changed.toString(), null), 200);
        try {
            assertThat(get(client, "ai/status").path("reason").asText()).isEqualTo("SETTINGS_DISABLED");
        } finally {
            var disabled = (tools.jackson.databind.node.ObjectNode) get(client, "settings").deepCopy();
            disabled.put("aiEnabled", true);
            data(send(client, "PUT", "settings", disabled.toString(), null), 200);
        }
    }

    @Test
    void incompleteModelResultKeepsDraftThenRetryPublishesAllFourteenAndLocalSvg() throws Exception {
        Client client = login();
        String original = "覆盖率夹具\n" + numberedFixture(14);
        String source = data(send(client, "POST", "notes", JSON.createObjectNode()
                .put("title", "多条制卡回归").put("original", original).put("requestedType", "CONCEPT")
                .put("allowAi", true).toString(), UUID.randomUUID()), 201).path("id").asText();
        var before = data(send(client, "POST", "notes/" + source + "/manual-draft", null, null), 200);
        var job = data(send(client, "POST", "notes/" + source + "/analysis-jobs",
                "{\"autoVisual\":true}", UUID.randomUUID()), 202).path("id").asText();
        assertThat(terminal(client, job).path("errorCode").asText()).isEqualTo("INCOMPLETE_COVERAGE");
        var untouched = get(client, "notes/" + source);
        assertThat(untouched.path("note").path("original").asText()).isEqualTo(original);
        assertThat(untouched.path("draft")).isEqualTo(before);

        data(send(client, "POST", "ai-jobs/" + job + "/retry", null, null), 200);
        assertThat(terminal(client, job).path("status").asText()).isEqualTo("SUCCEEDED");
        var recent = get(client, "ai-jobs?target=NOTE&id=" + source);
        var svgJob = java.util.stream.StreamSupport.stream(recent.spliterator(), false)
                .filter(row -> row.path("kind").asText().equals("SVG")).findFirst().orElseThrow();
        var image = terminal(client, svgJob.path("id").asText());
        assertThat(image.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(CALLS.get(original).get()).isEqualTo(2);
        String svg = send(client, "GET", "assets/" + image.path("resultAssetId").asText() + "/content", null, null).body();
        assertThat(svg).contains("记忆路线", "线索1", "线索14", "13–14 条");

        var draft = get(client, "notes/" + source).path("draft");
        assertThat(draft.path("answer").asText()).isEqualTo(numberedFixture(14));
        var card = data(send(client, "POST", "drafts/" + draft.path("id").asText() + "/confirm",
                JSON.createObjectNode().put("version", draft.path("version").asText()).toString(), UUID.randomUUID()), 200);
        assertThat(card.path("answer")).isEqualTo(draft.path("answer"));
        assertThat(card.path("visualAssetId").asText()).isEqualTo(image.path("resultAssetId").asText());
    }

    private static String numberedFixture(int count) {
        return java.util.stream.IntStream.rangeClosed(1, count).mapToObj(n -> n + ". 【线索" + n + "】保留规则。")
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private static void reply(HttpExchange exchange) throws IOException {
        try (exchange) {
            JsonNode request = JSON.readTree(exchange.getRequestBody());
            JsonNode messages = request.path("messages");
            String input = messages.path(messages.size()-1).path("content").asText();
            String mode = JSON.readTree(input).path("original").asText();
            int count = CALLS.computeIfAbsent(mode, ignored -> new AtomicInteger()).incrementAndGet();
            Block block = BLOCKS.get(mode);
            if (block != null) {
                block.entered.countDown();
                try {
                    block.release.await(12, TimeUnit.SECONDS);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                }
            }
            if ("provider-denied".equals(mode)) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            if ("limit-once".equals(mode) && count == 1) {
                exchange.getResponseHeaders().set("Retry-After", "1");
                exchange.sendResponseHeaders(429, -1);
                return;
            }
            String content = """
                    {"title":"测试模型草稿","category":"实验","memoryType":"CONCEPT","question":"模拟问题",
                    "answer":"模拟答案","mnemonic":"示意","practiceScene":"实践","visualScene":"场景","visualPrompt":"线条"}
                    """;
            if (mode.startsWith("覆盖率夹具")) {
                content = ((tools.jackson.databind.node.ObjectNode) JSON.readTree(content))
                        .put("answer", numberedFixture(count == 1 ? 13 : 14)).toString();
            }
            if ("blank-output".equals(mode)) content = "";
            if ("truncated-output".equals(mode)) content = "{";
            String finish = "truncated-output".equals(mode) ? "length" : "stop";
            byte[] payload = """
                    {"id":"test","object":"chat.completion","created":1760000000,"model":"deepseek-flash",
                     "choices":[{"index":0,"message":{"role":"assistant","content":%s},"finish_reason":"%s"}],
                     "usage":{"prompt_tokens":6,"completion_tokens":4,"total_tokens":10}}
                    """.formatted(JSON.writeValueAsString(content), finish).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, payload.length);
            exchange.getResponseBody().write(payload);
        }
    }

    private String create(Client client, String marker) throws Exception {
        return data(send(client, "POST", "notes", """
                {"title":"%s","original":"%s","category":"","requestedType":"CONCEPT","allowAi":true}
                """.formatted(marker, marker), UUID.randomUUID()), 201).path("id").asText();
    }

    private JsonNode start(Client client, String source, UUID key, int status) throws Exception {
        var reply = send(client, "POST", "notes/" + source + "/analysis-jobs", "{\"autoVisual\":false}", key);
        if (status == 202) return data(reply, status);
        assertThat(reply.statusCode()).as(reply.body()).isEqualTo(status);
        return JSON.readTree(reply.body());
    }

    private JsonNode terminal(Client client, String id) throws Exception {
        JsonNode current;
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        do {
            current = get(client, "ai-jobs/" + id);
            if (!Arrays.asList("QUEUED","RUNNING").contains(current.path("status").asText())) return current;
            Thread.sleep(120);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("队列未进入终态: " + current);
    }

    private Client login() throws Exception {
        var browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
        JsonNode csrf = data(send(new Client(browser, "", ""), "GET", "auth/csrf", null, null), 200);
        var login = HttpRequest.newBuilder(url("auth/login")).header(csrf.path("headerName").asText(),csrf.path("token").asText())
                .header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("username=queue-user&password=queue-test-only")).build();
        assertThat(browser.send(login,HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);
        csrf = data(send(new Client(browser, "", ""), "GET", "auth/csrf", null, null), 200);
        return new Client(browser, csrf.path("headerName").asText(),csrf.path("token").asText());
    }

    private JsonNode get(Client client, String route) throws Exception { return data(send(client,"GET",route,null,null),200); }

    private HttpResponse<String> send(Client client, String method, String route, String body, UUID key) throws Exception {
        var req = HttpRequest.newBuilder(url(route)).timeout(Duration.ofSeconds(10))
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) req.header("Content-Type","application/json");
        if (!"GET".equals(method)) req.header(client.header, client.token);
        if (key != null) req.header("Idempotency-Key",key.toString());
        return client.browser.send(req.build(),HttpResponse.BodyHandlers.ofString());
    }

    private URI url(String route) { return URI.create("http://127.0.0.1:" + port + "/yitu/api/v1/" + route); }

    private JsonNode data(HttpResponse<String> body, int status) {
        assertThat(body.statusCode()).as(body.body()).isEqualTo(status);
        return JSON.readTree(body.body()).path("data");
    }

    private record Client(HttpClient browser, String header, String token) {}
    private static class Block {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
    }
}
