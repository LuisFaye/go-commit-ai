package com.llh.fastcommit.llm;

import com.intellij.openapi.progress.ProgressIndicator;
import com.llh.fastcommit.settings.FastCommitSettings;
import com.sun.net.httpserver.HttpServer;
import org.junit.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class OpenAiCompatibleClientTest {
    @Test
    public void resolvesBaseAndFullEndpoints() {
        assertEquals(
                "https://example.com/v1/chat/completions",
                OpenAiCompatibleClient.resolveEndpoint("https://example.com/v1/")
        );
        assertEquals(
                "https://example.com/chat/completions",
                OpenAiCompatibleClient.resolveEndpoint("https://example.com/chat/completions")
        );
        assertEquals(
                "https://example.com/v1/models",
                OpenAiCompatibleClient.resolveModelsEndpoint("https://example.com/v1/chat/completions")
        );
    }

    @Test
    public void extractsTextContent() {
        String response = "{\"choices\":[{\"message\":{\"content\":\"feat(api): 增加登录接口\"}}]}";
        assertEquals("feat(api): 增加登录接口", OpenAiCompatibleClient.extractMessage(response));
        assertEquals(
                "fix: 修复空响应",
                OpenAiCompatibleClient.extractMessage("{\"choices\":[{\"text\":\"fix: 修复空响应\"}]}")
        );
        assertEquals(
                "docs: 更新说明",
                OpenAiCompatibleClient.extractMessage("{\"output_text\":\"docs: 更新说明\"}")
        );
    }

    @Test
    public void explainsReasoningTokenExhaustionWithoutReturningReasoning() {
        String response = "{\"choices\":[{\"finish_reason\":\"length\",\"message\":{\"content\":null,\"reasoning_content\":\"internal\"}}]}";
        assertTrue(OpenAiCompatibleClient.extractMessage(response).isEmpty());
        assertTrue(OpenAiCompatibleClient.describeEmptyResponse(response).contains("Token 上限"));
    }

    @Test
    public void extractsAndSortsModels() {
        String response = "{\"data\":[{\"id\":\"deepseek-v4-pro\"},{\"id\":\"deepseek-v4-flash\"},{\"id\":\"deepseek-v4-flash\"}]}";
        assertEquals(
                java.util.List.of("deepseek-v4-flash", "deepseek-v4-pro"),
                OpenAiCompatibleClient.extractModels(response)
        );
    }

    @Test
    public void sendsExactlyOneRequestWithSelectedDiff() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            boolean streaming = requestBody.get().contains("\"stream\":true");
            String responseText = streaming
                    ? "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hidden\",\"content\":\"\"},\"finish_reason\":null}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"fix(api): \"},\"finish_reason\":null}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"修复登录校验\"},\"finish_reason\":null}]}\n\n"
                    + "data: {\"choices\":[{\"delta\":{\"content\":\"\"},\"finish_reason\":\"stop\"}]}\n\n"
                    + "data: [DONE]\n\n"
                    : "{\"choices\":[{\"message\":{\"content\":\"fix(api): 修复登录校验\"}}]}";
            byte[] response = responseText.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set(
                    "Content-Type",
                    streaming ? "text/event-stream" : "application/json"
            );
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.createContext("/v1/models", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] response = "{\"data\":[{\"id\":\"deepseek-v4-flash\"},{\"id\":\"deepseek-v4-pro\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();
        try {
            FastCommitSettings settings = new FastCommitSettings();
            settings.baseUrl = "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/v1";
            settings.model = "deepseek-v4-flash";
            settings.timeoutSeconds = 10;
            String result = new OpenAiCompatibleClient().generate(
                    settings,
                    "local-test-key",
                    "diff --git a/A.java b/A.java\n-old\n+new",
                    progressIndicator()
            );
            assertEquals("fix(api): 修复登录校验", result);
            assertEquals(1, requests.get());
            assertEquals("Bearer local-test-key", authorization.get());
            assertTrue(requestBody.get().contains("diff --git a/A.java b/A.java"));
            assertTrue(requestBody.get().contains("\"thinking\":{\"type\":\"disabled\"}"));

            StringBuilder streamed = new StringBuilder();
            String streamedResult = new OpenAiCompatibleClient().generateStreaming(
                    settings,
                    "local-test-key",
                    "diff --git a/A.java b/A.java\n-old\n+new",
                    progressIndicator(),
                    streamed::append
            );
            assertEquals("fix(api): 修复登录校验", streamedResult);
            assertEquals(streamedResult, streamed.toString());
            assertTrue(requestBody.get().contains("\"stream\":true"));
            assertEquals(2, requests.get());

            assertEquals(
                    java.util.List.of("deepseek-v4-flash", "deepseek-v4-pro"),
                    new OpenAiCompatibleClient().listModels(
                            settings.baseUrl,
                            "local-test-key",
                            10,
                            progressIndicator()
                    )
            );
            assertEquals(3, requests.get());
        } finally {
            server.stop(0);
        }
    }

    private static ProgressIndicator progressIndicator() {
        return (ProgressIndicator) Proxy.newProxyInstance(
                ProgressIndicator.class.getClassLoader(),
                new Class<?>[]{ProgressIndicator.class},
                (proxy, method, arguments) -> {
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) {
                        return false;
                    }
                    if (type == int.class) {
                        return 0;
                    }
                    if (type == double.class) {
                        return 0.0D;
                    }
                    return null;
                }
        );
    }
}
