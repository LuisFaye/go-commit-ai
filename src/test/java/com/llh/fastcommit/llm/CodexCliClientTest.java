package com.llh.fastcommit.llm;

import com.llh.fastcommit.settings.FastCommitSettings;
import org.junit.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CodexCliClientTest {
    @Test
    public void buildsIsolatedReadOnlyCommandWithoutProjectDirectory() {
        FastCommitSettings settings = new FastCommitSettings();
        settings.codexExecutable = "/opt/codex/bin/codex";
        settings.codexModel = "gpt-test";
        Path temporaryDirectory = Path.of("/tmp/go-commit-ai-test");

        List<String> command = CodexCliClient.buildCommand(settings, temporaryDirectory);

        assertEquals("/opt/codex/bin/codex", command.get(0));
        assertTrue(command.containsAll(List.of(
                "exec",
                "--ephemeral",
                "--ignore-user-config",
                "--ignore-rules",
                "--disable",
                "plugins",
                "--sandbox",
                "read-only",
                "--skip-git-repo-check",
                "--json",
                "--model",
                "gpt-test",
                temporaryDirectory.toString(),
                "-"
        )));
        assertFalse(command.contains(System.getProperty("user.dir")));
    }

    @Test
    public void omitsModelWhenCodexDefaultShouldBeUsed() {
        FastCommitSettings settings = new FastCommitSettings();
        settings.codexModel = "";

        List<String> command = CodexCliClient.buildCommand(settings, Path.of("/tmp/codex"));

        assertFalse(command.contains("--model"));
    }

    @Test
    public void extractsOnlyAgentMessagesAndErrors() {
        assertEquals(
                "feat: 支持 Codex 登录",
                CodexCliClient.extractAgentMessage(
                        "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\","
                                + "\"text\":\"feat: 支持 Codex 登录\"}}"
                )
        );
        assertEquals(
                "",
                CodexCliClient.extractAgentMessage(
                        "{\"type\":\"item.completed\",\"item\":{\"type\":\"command_execution\","
                                + "\"text\":\"ignored\"}}"
                )
        );
        assertEquals(
                "登录失效",
                CodexCliClient.extractEventError(
                        "{\"type\":\"turn.failed\",\"error\":{\"message\":\"登录失效\"}}"
                )
        );
    }

    @Test
    public void requiresAllIsolationAndStreamingOptions() {
        String completeHelp = "--ephemeral --ignore-user-config --ignore-rules "
                + "--disable --sandbox --json";

        assertTrue(CodexCliClient.supportsRequiredOptions(completeHelp));
        assertFalse(CodexCliClient.supportsRequiredOptions(
                "--ephemeral --ignore-user-config --sandbox --json"
        ));
    }

    @Test
    public void prependsCodexBinDirectoryForEnvNodeShebang() {
        String executable = Path.of("/Users/test/.nvm/versions/node/v24/bin/codex").toString();
        String existingPath = "/usr/bin:/bin";

        String path = CodexCliClient.withExecutableDirectory(existingPath, executable);

        assertEquals(
                Path.of(executable).getParent() + java.io.File.pathSeparator + existingPath,
                path
        );
    }

    @Test
    public void retainsRequiredFlagsBeyondOldHelpOutputLimit() {
        StringBuilder output = new StringBuilder();
        CodexCliClient.appendLimited(output, "x".repeat(2500), 16000);
        CodexCliClient.appendLimited(
                output,
                "--ephemeral --ignore-user-config --ignore-rules --disable --sandbox --json",
                16000
        );

        assertTrue(CodexCliClient.supportsRequiredOptions(output.toString()));
        assertTrue(output.length() > 2000);
    }
}
