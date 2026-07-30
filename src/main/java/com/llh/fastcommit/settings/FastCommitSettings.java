package com.llh.fastcommit.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.util.xmlb.XmlSerializerUtil;
import org.jetbrains.annotations.NotNull;

@State(name = "FastCommitAISettings", storages = @Storage("FastCommitAISettings.xml"))
public final class FastCommitSettings implements PersistentStateComponent<FastCommitSettings> {
    public static final String PROVIDER_OPENAI_COMPATIBLE = "OPENAI_COMPATIBLE";
    public static final String PROVIDER_CODEX_CLI = "CODEX_CLI";

    public String provider = PROVIDER_OPENAI_COMPATIBLE;
    public String baseUrl = "https://api.openai.com/v1";
    public String model = "";
    public String codexExecutable = "codex";
    public String codexModel = "";
    public String prompt = "根据所选 Git diff 生成一条中文提交信息。格式为 <type>(<scope>): <描述>。只输出提交信息，不要解释，不超过 50 个中文字符。";
    public int maxDiffCharacters = 6000;
    public int maxOutputTokens = 256;
    public int timeoutSeconds = 45;

    public static FastCommitSettings getInstance() {
        return ApplicationManager.getApplication().getService(FastCommitSettings.class);
    }

    @Override
    public FastCommitSettings getState() {
        return this;
    }

    @Override
    public void loadState(@NotNull FastCommitSettings state) {
        XmlSerializerUtil.copyBean(state, this);
        normalize();
    }

    public void normalize() {
        provider = PROVIDER_CODEX_CLI.equals(provider) ? PROVIDER_CODEX_CLI : PROVIDER_OPENAI_COMPATIBLE;
        baseUrl = textOrDefault(baseUrl, "https://api.openai.com/v1");
        model = model == null ? "" : model.trim();
        codexExecutable = textOrDefault(codexExecutable, "codex");
        codexModel = codexModel == null ? "" : codexModel.trim();
        prompt = textOrDefault(prompt, "根据所选 Git diff 生成一条简洁的中文提交信息，只输出提交信息。");
        maxDiffCharacters = clamp(maxDiffCharacters, 1000, 20000);
        maxOutputTokens = clamp(maxOutputTokens, 32, 1024);
        timeoutSeconds = clamp(timeoutSeconds, 10, 180);
    }

    public boolean usesCodexCli() {
        return PROVIDER_CODEX_CLI.equals(provider);
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String textOrDefault(String value, String defaultValue) {
        return value == null || value.trim().isEmpty() ? defaultValue : value.trim();
    }
}
