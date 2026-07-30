package com.llh.fastcommit.llm;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.progress.ProgressIndicator;
import com.llh.fastcommit.settings.FastCommitSettings;
import org.jetbrains.annotations.NotNull;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class CodexCliClient {
    private static final int MAX_ERROR_CHARACTERS = 2000;
    private static final int MAX_COMMAND_OUTPUT_CHARACTERS = 16000;
    private static final long POLL_MILLIS = 50L;
    private static final long TYPING_DELAY_MILLIS = 18L;

    public String checkStatus(
            @NotNull String executable,
            int timeoutSeconds,
            @NotNull ProgressIndicator indicator
    ) throws Exception {
        CommandResult version = runSimpleCommand(
                List.of(executable, "--version"),
                timeoutSeconds,
                indicator
        );
        if (version.exitCode != 0) {
            throw commandFailure("Codex CLI 启动失败", version);
        }
        CommandResult login = runSimpleCommand(
                List.of(executable, "login", "status"),
                timeoutSeconds,
                indicator
        );
        if (login.exitCode != 0) {
            throw new IllegalStateException(
                    "Codex CLI 尚未登录。请在终端执行 codex login 后重试。\n" + usefulOutput(login)
            );
        }
        CommandResult help = runSimpleCommand(
                List.of(executable, "exec", "--help"),
                timeoutSeconds,
                indicator
        );
        if (help.exitCode != 0 || !supportsRequiredOptions(help.stdout)) {
            throw new IllegalStateException("当前 Codex CLI 版本不支持安全调用所需参数，请升级 Codex CLI 后重试。");
        }
        return firstNonBlank(version.stdout, "Codex CLI") + "\n"
                + firstNonBlank(login.stdout, "已检测到 Codex 登录信息");
    }

    public String generateStreaming(
            @NotNull FastCommitSettings settings,
            @NotNull String diff,
            @NotNull ProgressIndicator indicator,
            @NotNull Consumer<String> onContentDelta
    ) throws Exception {
        Path workingDirectory = Files.createTempDirectory("go-commit-ai-codex-");
        Process process = null;
        try {
            process = startProcess(buildCommand(settings, workingDirectory), workingDirectory);
            StringBuilder stderr = new StringBuilder();
            Thread stderrReader = drain(process.getErrorStream(), stderr, MAX_ERROR_CHARACTERS);
            try (Writer writer = new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8)) {
                writer.write(buildPrompt(settings.prompt, diff));
            }
            StringBuilder latestMessage = new StringBuilder();
            StringBuilder eventErrors = new StringBuilder();
            consumeJsonLines(
                    process,
                    process.getInputStream(),
                    settings.timeoutSeconds,
                    indicator,
                    latestMessage,
                    eventErrors,
                    onContentDelta
            );
            int exitCode = process.waitFor();
            stderrReader.join(1000L);
            if (exitCode != 0) {
                String details = firstNonBlank(eventErrors.toString(), stderr.toString(), "未知错误");
                if (details.contains("unexpected argument") || details.contains("unknown option")) {
                    details = "当前 Codex CLI 版本不支持所需参数，请升级后重试。\n" + details;
                }
                throw new IllegalStateException(
                        "Codex CLI 生成失败（退出码 " + exitCode + "）："
                                + details
                );
            }
            String generated = clean(latestMessage.toString());
            if (generated.isBlank()) {
                throw new IllegalStateException(
                        "Codex CLI 没有返回提交信息："
                                + firstNonBlank(eventErrors.toString(), stderr.toString(), "未收到 agent_message")
                );
            }
            return generated;
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
            deleteTemporaryDirectory(workingDirectory);
        }
    }

    static List<String> buildCommand(FastCommitSettings settings, Path workingDirectory) {
        List<String> command = new ArrayList<>();
        command.add(settings.codexExecutable);
        command.add("exec");
        command.add("--ephemeral");
        command.add("--ignore-user-config");
        command.add("--ignore-rules");
        command.add("--disable");
        command.add("plugins");
        command.add("--sandbox");
        command.add("read-only");
        command.add("--skip-git-repo-check");
        command.add("--color");
        command.add("never");
        command.add("--json");
        command.add("-C");
        command.add(workingDirectory.toString());
        if (!settings.codexModel.isBlank()) {
            command.add("--model");
            command.add(settings.codexModel);
        }
        command.add("-");
        return command;
    }

    static String extractAgentMessage(String line) {
        try {
            JsonObject root = JsonParser.parseString(line).getAsJsonObject();
            String type = stringValue(root, "type");
            if (!"item.completed".equals(type) && !"item.updated".equals(type)) {
                return "";
            }
            JsonObject item = root.getAsJsonObject("item");
            if (item == null || !"agent_message".equals(stringValue(item, "type"))) {
                return "";
            }
            return stringValue(item, "text");
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    static String extractEventError(String line) {
        try {
            JsonObject root = JsonParser.parseString(line).getAsJsonObject();
            String type = stringValue(root, "type");
            if (!"error".equals(type) && !"turn.failed".equals(type)) {
                return "";
            }
            String message = stringValue(root, "message");
            if (!message.isBlank()) {
                return message;
            }
            JsonObject error = root.getAsJsonObject("error");
            return error == null ? "" : stringValue(error, "message");
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    static boolean supportsRequiredOptions(String help) {
        return List.of(
                "--ephemeral",
                "--ignore-user-config",
                "--ignore-rules",
                "--disable",
                "--sandbox",
                "--json"
        ).stream().allMatch(help::contains);
    }

    private static void consumeJsonLines(
            Process process,
            InputStream stdout,
            int timeoutSeconds,
            ProgressIndicator indicator,
            StringBuilder latestMessage,
            StringBuilder eventErrors,
            Consumer<String> onContentDelta
    ) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stdout, StandardCharsets.UTF_8))) {
            while (process.isAlive() || reader.ready()) {
                ensureRunning(process, indicator, deadline);
                if (!reader.ready()) {
                    TimeUnit.MILLISECONDS.sleep(POLL_MILLIS);
                    continue;
                }
                String line = reader.readLine();
                if (line == null) {
                    break;
                }
                String message = extractAgentMessage(line);
                if (!message.isBlank()) {
                    appendMessage(latestMessage, message, indicator, onContentDelta);
                }
                String eventError = extractEventError(line);
                if (!eventError.isBlank()) {
                    appendLimited(eventErrors, eventError, MAX_ERROR_CHARACTERS);
                }
            }
            String line;
            while ((line = reader.readLine()) != null) {
                String message = extractAgentMessage(line);
                if (!message.isBlank()) {
                    appendMessage(latestMessage, message, indicator, onContentDelta);
                }
                String eventError = extractEventError(line);
                if (!eventError.isBlank()) {
                    appendLimited(eventErrors, eventError, MAX_ERROR_CHARACTERS);
                }
            }
        }
    }

    private static void appendMessage(
            StringBuilder current,
            String message,
            ProgressIndicator indicator,
            Consumer<String> onContentDelta
    ) throws Exception {
        String delta;
        if (message.startsWith(current.toString())) {
            delta = message.substring(current.length());
        } else {
            current.setLength(0);
            delta = message;
        }
        if (delta.isEmpty()) {
            return;
        }
        if (current.isEmpty()) {
            for (int offset = 0; offset < delta.length();) {
                indicator.checkCanceled();
                int next = offset + Character.charCount(delta.codePointAt(offset));
                String part = delta.substring(offset, next);
                current.append(part);
                onContentDelta.accept(part);
                offset = next;
                TimeUnit.MILLISECONDS.sleep(TYPING_DELAY_MILLIS);
            }
        } else {
            current.append(delta);
            onContentDelta.accept(delta);
        }
    }

    private static void ensureRunning(
            Process process,
            ProgressIndicator indicator,
            long deadline
    ) {
        if (indicator.isCanceled()) {
            process.destroyForcibly();
        }
        indicator.checkCanceled();
        if (System.nanoTime() > deadline) {
            process.destroyForcibly();
            throw new IllegalStateException("Codex CLI 生成超时，请提高超时时间后重试。");
        }
    }

    private static CommandResult runSimpleCommand(
            List<String> command,
            int timeoutSeconds,
            ProgressIndicator indicator
    ) throws Exception {
        Process process = startProcess(command, null);
        StringBuilder stdout = new StringBuilder();
        StringBuilder stderr = new StringBuilder();
        Thread stdoutReader = drain(
                process.getInputStream(),
                stdout,
                MAX_COMMAND_OUTPUT_CHARACTERS
        );
        Thread stderrReader = drain(process.getErrorStream(), stderr, MAX_ERROR_CHARACTERS);
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        try {
            while (!process.waitFor(POLL_MILLIS, TimeUnit.MILLISECONDS)) {
                ensureRunning(process, indicator, deadline);
            }
            stdoutReader.join(1000L);
            stderrReader.join(1000L);
            return new CommandResult(process.exitValue(), stdout.toString().trim(), stderr.toString().trim());
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
        }
    }

    private static Process startProcess(List<String> command, Path workingDirectory) throws IOException {
        List<String> resolvedCommand = resolveCodexCommand(command);
        try {
            return createProcessBuilder(resolvedCommand, workingDirectory).start();
        } catch (IOException firstFailure) {
            Optional<String> fallback = findCodexExecutable(command.get(0));
            if (fallback.isPresent()) {
                List<String> resolved = new ArrayList<>(command);
                resolved.set(0, fallback.get());
                return createProcessBuilder(resolved, workingDirectory).start();
            }
            throw new IOException("找不到 Codex CLI。请安装 Codex，或填写完整命令路径；"
                    + "macOS/Linux 可执行 which codex，Windows 可执行 where codex 查询。", firstFailure);
        }
    }

    private static ProcessBuilder createProcessBuilder(List<String> command, Path workingDirectory) {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.environment().remove("CODEX_API_KEY");
        String path = builder.environment().getOrDefault("PATH", "");
        builder.environment().put("PATH", withExecutableDirectory(path, command.get(0)));
        if (workingDirectory != null) {
            builder.directory(workingDirectory.toFile());
        }
        return builder;
    }

    static String withExecutableDirectory(String currentPath, String executable) {
        try {
            Path executablePath = Path.of(executable);
            if (!executablePath.isAbsolute() && executablePath.getParent() == null) {
                return currentPath;
            }
            Path parent = executablePath.toAbsolutePath().getParent();
            if (parent == null) {
                return currentPath;
            }
            String directory = parent.toString();
            return currentPath == null || currentPath.isBlank()
                    ? directory
                    : directory + File.pathSeparator + currentPath;
        } catch (RuntimeException ignored) {
            return currentPath;
        }
    }

    private static List<String> resolveCodexCommand(List<String> command) {
        Optional<String> executable = findCodexExecutable(command.get(0));
        if (executable.isEmpty()) {
            return command;
        }
        List<String> resolved = new ArrayList<>(command);
        resolved.set(0, executable.get());
        return resolved;
    }

    private static Optional<String> findCodexExecutable(String configured) {
        if (!"codex".equals(configured)) {
            return Optional.empty();
        }
        String userHome = System.getProperty("user.home", "");
        List<Path> candidates = new ArrayList<>();
        if (!userHome.isBlank()) {
            Path home = Path.of(userHome);
            candidates.add(home.resolve(".local/bin/codex"));
            candidates.add(home.resolve(".volta/bin/codex"));
            candidates.add(home.resolve("AppData/Roaming/npm/codex.cmd"));
            Path nvmVersions = home.resolve(".nvm/versions/node");
            if (Files.isDirectory(nvmVersions)) {
                try (var versions = Files.list(nvmVersions)) {
                    versions.sorted(Comparator.reverseOrder())
                            .map(path -> path.resolve("bin/codex"))
                            .forEach(candidates::add);
                } catch (IOException ignored) {
                }
            }
        }
        candidates.add(Path.of("/opt/homebrew/bin/codex"));
        candidates.add(Path.of("/usr/local/bin/codex"));
        return candidates.stream()
                .filter(Files::isRegularFile)
                .map(Path::toString)
                .findFirst();
    }

    private static Thread drain(InputStream input, StringBuilder output, int maximumCharacters) {
        Thread thread = new Thread(() -> {
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(input, StandardCharsets.UTF_8)
            )) {
                String line;
                while ((line = reader.readLine()) != null) {
                    appendLimited(output, line, maximumCharacters);
                }
            } catch (IOException ignored) {
            }
        }, "go-commit-ai-codex-output");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    static void appendLimited(StringBuilder output, String value, int maximumCharacters) {
        synchronized (output) {
            if (output.length() >= maximumCharacters) {
                return;
            }
            if (!output.isEmpty()) {
                output.append('\n');
            }
            int remaining = maximumCharacters - output.length();
            output.append(value, 0, Math.min(value.length(), remaining));
        }
    }

    private static String buildPrompt(String instructions, String diff) {
        return instructions
                + "\n\n只分析下面 Commit 面板中勾选的变更。不要读取文件、调用工具或推测未提供的项目内容。"
                + "\n只输出最终提交信息，不要解释。\n\nGit Diff:\n"
                + diff;
    }

    private static String clean(String value) {
        String result = value.trim();
        if (result.startsWith("```") && result.endsWith("```")) {
            result = result.replaceFirst("^```[a-zA-Z]*\\s*", "")
                    .replaceFirst("\\s*```$", "")
                    .trim();
        }
        if ((result.startsWith("\"") && result.endsWith("\""))
                || (result.startsWith("'") && result.endsWith("'"))) {
            result = result.substring(1, result.length() - 1).trim();
        }
        return result;
    }

    private static String stringValue(JsonObject object, String name) {
        return object.has(name) && object.get(name).isJsonPrimitive()
                ? object.get(name).getAsString()
                : "";
    }

    private static IllegalStateException commandFailure(String prefix, CommandResult result) {
        return new IllegalStateException(prefix + "：" + usefulOutput(result));
    }

    private static String usefulOutput(CommandResult result) {
        return firstNonBlank(result.stderr, result.stdout, "未知错误");
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static void deleteTemporaryDirectory(Path directory) {
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private record CommandResult(int exitCode, String stdout, String stderr) {
    }
}
