package com.yitu.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.ResponseFormat;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通过官方 Starter 发出真实 HTTP 请求。默认目标只监听回环地址，
 * 用模拟响应分别核对协议、坏响应和超时，官网请求单独显式开启。
 */
class DeepSeekStarterTest {
    private static final JsonMapper JSON = new JsonMapper();
    private static final AtomicReference<JsonNode> REQUEST = new AtomicReference<>();
    private static final ExecutorService HANDLERS = Executors.newVirtualThreadPerTaskExecutor();
    private static HttpServer server;

    @Test
    void handlesProviderContractAndErrorShapes() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(HANDLERS);
        server.createContext("/chat/completions", exchange -> {
            try (exchange) {
                var request = JSON.readTree(exchange.getRequestBody());
                REQUEST.set(request);
                String prompt = request.path("messages").get(0).path("content").asText();
                String content = "{\"summary\":\"忆途\"}";
                String finish = "stop";
                if (prompt.contains("blank")) content = "";
                if (prompt.contains("truncated")) {
                    content = "{";
                    finish = "length";
                }
                if (prompt.contains("slow")) {
                    try {
                        Thread.sleep(1800);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                var reply = """
                        {"id":"test","object":"chat.completion","created":1760000000,"model":"deepseek-flash",
                        "choices":[{"index":0,"message":{"role":"assistant","content":%s},"finish_reason":"%s"}],
                        "usage":{"prompt_tokens":6,"completion_tokens":4,"total_tokens":10}}
                        """.formatted(JSON.writeValueAsString(content), finish);
                byte[] bytes = reply.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (IOException ignored) {
                // 超时用例里客户端已关闭连接，服务端写回失败属于预期。
            }
        });
        server.start();

        try (var context = start("http://127.0.0.1:" + server.getAddress().getPort(), "test-only", "750ms")) {
            ChatClient client = context.getBean(ChatClient.Builder.class).build();
            var result = call(client, "return a JSON object");
            assertThat(JSON.readValue(result.getResult().getOutput().getText(), ProbeResult.class).summary())
                    .isEqualTo("忆途");
            assertThat(result.getMetadata().getUsage().getTotalTokens()).isEqualTo(10);
            assertThat(REQUEST.get().path("model").asText()).isEqualTo("deepseek-flash");
            assertThat(REQUEST.get().path("response_format").path("type").asText()).isEqualTo("json_object");
            assertThat(REQUEST.get().path("thinking").path("type").asText()).isEqualTo("disabled");

            var blank = call(client, "return blank JSON");
            assertThat(blank == null ? null : blank.getResult().getOutput().getText()).isNullOrEmpty();
            var truncated = call(client, "return truncated JSON");
            assertThat(truncated.getResult().getMetadata().getFinishReason()).isEqualToIgnoringCase("length");
            assertThatThrownBy(() -> call(client, "return slow JSON")).hasRootCauseInstanceOf(HttpTimeoutException.class);
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "YITU_TEST_LIVE_DEEPSEEK", matches = "true")
    void verifiesOfficialDeepSeekEndpoint() {
        String key = System.getenv("DEEPSEEK_API_KEY");
        assertThat(key != null && !key.isBlank()).as("must provide a private DEEPSEEK_API_KEY").isTrue();
        try (var context = start("https://api.deepseek.com", key, "120s")) {
            var response = call(context.getBean(ChatClient.Builder.class).build(),
                    "Return a JSON object with field summary set to yitu. Output JSON only.");
            assertThat(response.getResult().getMetadata().getFinishReason()).isEqualToIgnoringCase("stop");
            assertThat(JSON.readValue(response.getResult().getOutput().getText(), ProbeResult.class).summary())
                    .isEqualToIgnoringCase("yitu");
        }
    }

    private static org.springframework.context.ConfigurableApplicationContext start(
            String baseUrl, String key, String timeout) {
        // 禁止将 Key 作为命令行参数传给外部进程；这里通过 JVM 内部属性给测试容器。
        var app = new SpringApplicationBuilder(ProbeConfiguration.class)
                .web(org.springframework.boot.WebApplicationType.NONE);
        app.initializers(context -> org.springframework.test.context.support.TestPropertySourceUtils
                .addInlinedPropertiesToEnvironment(context,
                        "spring.ai.model.chat=deepseek",
                        "spring.ai.deepseek.base-url=" + baseUrl,
                        "spring.ai.deepseek.api-key=" + key,
                        "spring.ai.deepseek.chat.model=deepseek-flash",
                        "spring.http.clients.imperative.factory=jdk",
                        "spring.http.clients.read-timeout=" + timeout,
                        "spring.ai.retry.max-attempts=1"));
        return app.run();
    }

    private static ChatResponse call(ChatClient client, String prompt) {
        var options = DeepSeekChatOptions.builder().disableThinking()
                .responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_OBJECT).build());
        return client.prompt().options(options).user(prompt).call().chatResponse();
    }

    @AfterAll
    static void stopServer() {
        if (server != null) server.stop(0);
        HANDLERS.shutdownNow();
    }

    private record ProbeResult(String summary) {}

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
    static class ProbeConfiguration {}
}
