package com.llh.fastcommit.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.progress.ProgressIndicator;
import com.llh.fastcommit.settings.FastCommitSettings;
import org.jetbrains.annotations.NotNull;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

public final class OpenAiCompatibleClient {
    public String generate(
            @NotNull FastCommitSettings settings,
            @NotNull String apiKey,
            @NotNull String diff,
            @NotNull ProgressIndicator indicator
    ) throws Exception {
        HttpClient client = createHttpClient(settings.timeoutSeconds);
        HttpRequest request = createChatRequest(settings, apiKey, diff, false);
        CompletableFuture<HttpResponse<String>> future =
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> response = waitForResponse(future, indicator);
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "模型接口返回 HTTP " + response.statusCode() + "：" + extractError(response.body())
            );
        }
        String message = extractMessage(response.body()).trim();
        if (message.isEmpty()) {
            throw new IllegalStateException(describeEmptyResponse(response.body()));
        }
        return clean(message);
    }

    public String generateStreaming(
            @NotNull FastCommitSettings settings,
            @NotNull String apiKey,
            @NotNull String diff,
            @NotNull ProgressIndicator indicator,
            @NotNull Consumer<String> onContentDelta
    ) throws Exception {
        HttpClient client = createHttpClient(settings.timeoutSeconds);
        HttpRequest request = createChatRequest(settings, apiKey, diff, true);
        HttpResponse<InputStream> response = waitForResponse(
                client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream()),
                indicator
        );
        try (InputStream input = response.body()) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                String errorBody = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                throw new IllegalStateException(
                        "模型接口返回 HTTP " + response.statusCode() + "：" + extractError(errorBody)
                );
            }
            String contentType = response.headers().firstValue("Content-Type").orElse("");
            if (!contentType.toLowerCase().contains("text/event-stream")) {
                String responseBody = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                String message = clean(extractMessage(responseBody));
                if (message.isEmpty()) {
                    throw new IllegalStateException(describeEmptyResponse(responseBody));
                }
                onContentDelta.accept(message);
                return message;
            }
            return consumeEventStream(input, indicator, onContentDelta);
        }
    }

    public List<String> listModels(
            @NotNull String baseUrl,
            @NotNull String apiKey,
            int timeoutSeconds,
            @NotNull ProgressIndicator indicator
    ) throws Exception {
        HttpClient client = createHttpClient(timeoutSeconds);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(resolveModelsEndpoint(baseUrl)))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("Authorization", "Bearer " + apiKey)
                .GET()
                .build();
        HttpResponse<String> response = waitForResponse(
                client.sendAsync(request, HttpResponse.BodyHandlers.ofString()),
                indicator
        );
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException(
                    "获取模型失败，HTTP " + response.statusCode() + "：" + extractError(response.body())
            );
        }
        List<String> models = extractModels(response.body());
        if (models.isEmpty()) {
            throw new IllegalStateException("接口返回成功，但模型列表为空");
        }
        return models;
    }

    static String resolveEndpoint(String baseUrl) {
        String value = trimTrailingSlash(baseUrl);
        return value.endsWith("/chat/completions") ? value : value + "/chat/completions";
    }

    static String resolveModelsEndpoint(String baseUrl) {
        String value = trimTrailingSlash(baseUrl);
        if (value.endsWith("/chat/completions")) {
            value = value.substring(0, value.length() - "/chat/completions".length());
        }
        return value.endsWith("/models") ? value : value + "/models";
    }

    static String extractMessage(String responseBody) {
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        String outputText = stringValue(root.get("output_text"));
        if (!outputText.isBlank()) {
            return outputText;
        }
        JsonArray choices = root.getAsJsonArray("choices");
        if (choices == null || choices.isEmpty()) {
            return "";
        }
        JsonObject choice = choices.get(0).getAsJsonObject();
        JsonObject message = choice.getAsJsonObject("message");
        String content = extractContent(message == null ? null : message.get("content"));
        if (!content.isBlank()) {
            return content;
        }
        JsonObject delta = choice.getAsJsonObject("delta");
        content = extractContent(delta == null ? null : delta.get("content"));
        if (!content.isBlank()) {
            return content;
        }
        return stringValue(choice.get("text"));
    }

    static List<String> extractModels(String responseBody) {
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        JsonArray data = root.getAsJsonArray("data");
        if (data == null) {
            data = root.getAsJsonArray("models");
        }
        List<String> models = new ArrayList<>();
        if (data == null) {
            return models;
        }
        for (JsonElement element : data) {
            if (element.isJsonPrimitive()) {
                String value = stringValue(element);
                if (!value.isBlank()) {
                    models.add(value);
                }
            } else if (element.isJsonObject()) {
                String value = stringValue(element.getAsJsonObject().get("id"));
                if (!value.isBlank()) {
                    models.add(value);
                }
            }
        }
        return models.stream().distinct().sorted(Comparator.naturalOrder()).toList();
    }

    static String describeEmptyResponse(String responseBody) {
        try {
            JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
            JsonArray choices = root.getAsJsonArray("choices");
            if (choices != null && !choices.isEmpty()) {
                JsonObject choice = choices.get(0).getAsJsonObject();
                String finishReason = stringValue(choice.get("finish_reason"));
                JsonObject message = choice.getAsJsonObject("message");
                boolean hasReasoning = message != null
                        && !stringValue(message.get("reasoning_content")).isBlank();
                if ("length".equals(finishReason)) {
                    return "模型输出达到 Token 上限，尚未生成最终提交信息。请提高最大输出 Token，或选择非推理模型。";
                }
                if (hasReasoning) {
                    return "模型只返回了推理内容，没有生成最终提交信息。请关闭模型思考模式，或选择快速非推理模型。";
                }
                if (!finishReason.isBlank()) {
                    return "模型没有返回提交信息，finish_reason=" + finishReason;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return "模型响应中没有可识别的提交信息内容";
    }

    private static String extractContent(JsonElement content) {
        if (content == null || content.isJsonNull()) {
            return "";
        }
        if (content.isJsonPrimitive()) {
            return content.getAsString();
        }
        if (content.isJsonArray()) {
            StringBuilder result = new StringBuilder();
            for (JsonElement part : content.getAsJsonArray()) {
                if (part.isJsonObject() && part.getAsJsonObject().has("text")) {
                    result.append(stringValue(part.getAsJsonObject().get("text")));
                }
            }
            return result.toString();
        }
        return "";
    }

    private static String consumeEventStream(
            InputStream input,
            ProgressIndicator indicator,
            Consumer<String> onContentDelta
    ) throws Exception {
        StreamingState state = new StreamingState();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            StringBuilder eventData = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                indicator.checkCanceled();
                if (line.isEmpty()) {
                    processEventData(eventData, state, onContentDelta);
                    eventData.setLength(0);
                } else if (line.startsWith("data:")) {
                    if (!eventData.isEmpty()) {
                        eventData.append('\n');
                    }
                    eventData.append(line.substring(5).trim());
                }
            }
            processEventData(eventData, state, onContentDelta);
        }
        String result = clean(state.content.toString());
        if (result.isEmpty()) {
            throw new IllegalStateException(state.emptyMessage());
        }
        return result;
    }

    private static void processEventData(
            StringBuilder eventData,
            StreamingState state,
            Consumer<String> onContentDelta
    ) {
        if (eventData.isEmpty() || "[DONE]".contentEquals(eventData)) {
            return;
        }
        JsonObject root = JsonParser.parseString(eventData.toString()).getAsJsonObject();
        JsonArray choices = root.getAsJsonArray("choices");
        if (choices == null || choices.isEmpty()) {
            return;
        }
        JsonObject choice = choices.get(0).getAsJsonObject();
        String finishReason = stringValue(choice.get("finish_reason"));
        if (!finishReason.isBlank()) {
            state.finishReason = finishReason;
        }
        JsonObject delta = choice.getAsJsonObject("delta");
        if (delta == null) {
            delta = choice.getAsJsonObject("message");
        }
        if (delta != null && !stringValue(delta.get("reasoning_content")).isBlank()) {
            state.hasReasoning = true;
        }
        String content = extractContent(delta == null ? null : delta.get("content"));
        if (!content.isEmpty()) {
            state.content.append(content);
            onContentDelta.accept(content);
        }
    }

    private static HttpClient createHttpClient(int timeoutSeconds) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(15, timeoutSeconds)))
                .build();
    }

    private static HttpRequest createChatRequest(
            FastCommitSettings settings,
            String apiKey,
            String diff,
            boolean stream
    ) {
        JsonObject body = new JsonObject();
        body.addProperty("model", settings.model);
        body.addProperty("stream", stream);
        body.addProperty("max_tokens", settings.maxOutputTokens);
        if (supportsThinkingSwitch(settings.model)) {
            JsonObject thinking = new JsonObject();
            thinking.addProperty("type", "disabled");
            body.add("thinking", thinking);
        }
        JsonArray messages = new JsonArray();
        messages.add(message("system", settings.prompt));
        messages.add(message(
                "user",
                "只分析下面 Commit 面板中勾选的变更。不要推测未提供的项目内容。\n\nGit Diff:\n" + diff
        ));
        body.add("messages", messages);
        return HttpRequest.newBuilder()
                .uri(URI.create(resolveEndpoint(settings.baseUrl)))
                .timeout(Duration.ofSeconds(settings.timeoutSeconds))
                .header("Content-Type", "application/json")
                .header("Accept", stream ? "text/event-stream" : "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
    }

    private static boolean supportsThinkingSwitch(String model) {
        String value = model == null ? "" : model.trim().toLowerCase();
        return value.startsWith("deepseek-v4-");
    }

    private static String trimTrailingSlash(String baseUrl) {
        String value = baseUrl == null ? "" : baseUrl.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static String stringValue(JsonElement element) {
        return element == null || element.isJsonNull() || !element.isJsonPrimitive()
                ? ""
                : element.getAsString();
    }

    private static <T> HttpResponse<T> waitForResponse(
            CompletableFuture<HttpResponse<T>> future,
            ProgressIndicator indicator
    ) throws Exception {
        while (true) {
            if (indicator.isCanceled()) {
                future.cancel(true);
            }
            indicator.checkCanceled();
            try {
                return future.get(200, TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
            } catch (Exception exception) {
                future.cancel(true);
                throw exception;
            }
        }
    }

    private static JsonObject message(String role, String content) {
        JsonObject message = new JsonObject();
        message.addProperty("role", role);
        message.addProperty("content", content);
        return message;
    }

    private static String extractError(String responseBody) {
        try {
            JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
            JsonObject error = root.getAsJsonObject("error");
            if (error != null && error.has("message")) {
                return limit(error.get("message").getAsString(), 500);
            }
        } catch (RuntimeException ignored) {
        }
        return limit(responseBody, 500);
    }

    private static String clean(String value) {
        String result = value.trim();
        if (result.startsWith("```") && result.endsWith("```")) {
            result = result.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```$", "").trim();
        }
        if ((result.startsWith("\"") && result.endsWith("\""))
                || (result.startsWith("'") && result.endsWith("'"))) {
            result = result.substring(1, result.length() - 1).trim();
        }
        return result;
    }

    private static String limit(String value, int maximum) {
        if (value == null) {
            return "";
        }
        return value.length() <= maximum ? value : value.substring(0, maximum);
    }

    private static final class StreamingState {
        private final StringBuilder content = new StringBuilder();
        private String finishReason = "";
        private boolean hasReasoning;

        private String emptyMessage() {
            if ("length".equals(finishReason)) {
                return "模型输出达到 Token 上限，尚未生成最终提交信息。请提高最大输出 Token，或选择非推理模型。";
            }
            if (hasReasoning) {
                return "模型只返回了推理内容，没有生成最终提交信息。请关闭模型思考模式，或选择快速非推理模型。";
            }
            return finishReason.isBlank()
                    ? "模型流式响应中没有提交信息内容"
                    : "模型没有返回提交信息，finish_reason=" + finishReason;
        }
    }
}
