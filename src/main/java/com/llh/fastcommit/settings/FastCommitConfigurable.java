package com.llh.fastcommit.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.llh.fastcommit.llm.CodexCliClient;
import com.llh.fastcommit.llm.OpenAiCompatibleClient;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;

public final class FastCommitConfigurable implements Configurable {
    private static final String API_LABEL = "OpenAI Compatible API";
    private static final String CODEX_LABEL = "Codex CLI（复用当前登录）";

    private ComboBox<String> providerComboBox;
    private JBTextField baseUrlField;
    private JBPasswordField apiKeyField;
    private ComboBox<String> modelComboBox;
    private JButton fetchModelsButton;
    private JBTextField codexExecutableField;
    private JBTextField codexModelField;
    private JButton checkCodexButton;
    private JBLabel codexStatusLabel;
    private JPanel providerCards;
    private JBTextArea promptArea;
    private JBTextField maxDiffField;
    private JBTextField maxOutputField;
    private JBTextField timeoutField;
    private JPanel panel;

    @Override
    public @Nls String getDisplayName() {
        return "Go Commit AI";
    }

    @Override
    public @Nullable JComponent createComponent() {
        providerComboBox = new ComboBox<>(new String[]{API_LABEL, CODEX_LABEL});
        providerComboBox.addActionListener(event -> updateProviderCard());
        baseUrlField = new JBTextField();
        apiKeyField = new JBPasswordField();
        modelComboBox = new ComboBox<>();
        modelComboBox.setEditable(true);
        fetchModelsButton = new JButton("获取模型");
        fetchModelsButton.addActionListener(event -> fetchModels());
        codexExecutableField = new JBTextField();
        codexModelField = new JBTextField();
        checkCodexButton = new JButton("检测 Codex");
        checkCodexButton.addActionListener(event -> checkCodex());
        codexStatusLabel = new JBLabel(" ");
        promptArea = new JBTextArea(5, 48);
        promptArea.setLineWrap(true);
        promptArea.setWrapStyleWord(true);
        maxDiffField = new JBTextField();
        maxOutputField = new JBTextField();
        timeoutField = new JBTextField();

        JPanel modelPanel = new JPanel(new BorderLayout(8, 0));
        modelPanel.add(modelComboBox, BorderLayout.CENTER);
        JPanel modelActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        modelActions.add(fetchModelsButton);
        modelPanel.add(modelActions, BorderLayout.EAST);

        JPanel apiPanel = FormBuilder.createFormBuilder()
                .addLabeledComponent("接口地址：", baseUrlField)
                .addLabeledComponent("API Key：", apiKeyField)
                .addLabeledComponent("模型名称：", modelPanel)
                .addLabeledComponent("最大输出 Token：", maxOutputField)
                .addComponent(new JBLabel("API Key 使用 JetBrains PasswordSafe 保存。"))
                .getPanel();

        JPanel codexActions = new JPanel(new BorderLayout(8, 0));
        codexActions.add(codexExecutableField, BorderLayout.CENTER);
        JPanel checkPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        checkPanel.add(checkCodexButton);
        codexActions.add(checkPanel, BorderLayout.EAST);
        JPanel codexPanel = FormBuilder.createFormBuilder()
                .addLabeledComponent("Codex 命令：", codexActions)
                .addLabeledComponent("模型（可选）：", codexModelField)
                .addComponent(codexStatusLabel)
                .addComponent(new JBLabel("复用 codex login 登录；留空模型则使用 Codex 默认模型。"))
                .getPanel();

        providerCards = new JPanel(new CardLayout());
        providerCards.add(apiPanel, FastCommitSettings.PROVIDER_OPENAI_COMPATIBLE);
        providerCards.add(codexPanel, FastCommitSettings.PROVIDER_CODEX_CLI);

        JPanel form = FormBuilder.createFormBuilder()
                .addLabeledComponent("模型提供方：", providerComboBox)
                .addComponent(providerCards)
                .addLabeledComponent("生成规则：", new JBScrollPane(promptArea))
                .addLabeledComponent("最大 Diff 字符数：", maxDiffField)
                .addLabeledComponent("超时时间（秒）：", timeoutField)
                .addComponent(new JBLabel("只处理 Commit 面板中勾选的变更；生成结果不会自动提交。"))
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        panel = new JPanel(new BorderLayout());
        panel.add(form, BorderLayout.NORTH);
        reset();
        return panel;
    }

    @Override
    public boolean isModified() {
        FastCommitSettings settings = FastCommitSettings.getInstance();
        return !Objects.equals(selectedProvider(), settings.provider)
                || !Objects.equals(baseUrlField.getText().trim(), settings.baseUrl)
                || !Objects.equals(new String(apiKeyField.getPassword()).trim(), SecretStore.getApiKey())
                || !Objects.equals(selectedModel(), settings.model)
                || !Objects.equals(codexExecutableField.getText().trim(), settings.codexExecutable)
                || !Objects.equals(codexModelField.getText().trim(), settings.codexModel)
                || !Objects.equals(promptArea.getText().trim(), settings.prompt)
                || parseInteger(maxDiffField.getText(), settings.maxDiffCharacters) != settings.maxDiffCharacters
                || parseInteger(maxOutputField.getText(), settings.maxOutputTokens) != settings.maxOutputTokens
                || parseInteger(timeoutField.getText(), settings.timeoutSeconds) != settings.timeoutSeconds;
    }

    @Override
    public void apply() {
        FastCommitSettings settings = FastCommitSettings.getInstance();
        settings.provider = selectedProvider();
        settings.baseUrl = baseUrlField.getText();
        settings.model = selectedModel();
        settings.codexExecutable = codexExecutableField.getText();
        settings.codexModel = codexModelField.getText();
        settings.prompt = promptArea.getText();
        settings.maxDiffCharacters = parseInteger(maxDiffField.getText(), 6000);
        settings.maxOutputTokens = parseInteger(maxOutputField.getText(), 256);
        settings.timeoutSeconds = parseInteger(timeoutField.getText(), 45);
        settings.normalize();
        SecretStore.setApiKey(new String(apiKeyField.getPassword()));
        reset();
    }

    @Override
    public void reset() {
        if (baseUrlField == null) {
            return;
        }
        FastCommitSettings settings = FastCommitSettings.getInstance();
        settings.normalize();
        providerComboBox.setSelectedItem(settings.usesCodexCli() ? CODEX_LABEL : API_LABEL);
        baseUrlField.setText(settings.baseUrl);
        apiKeyField.setText(SecretStore.getApiKey());
        modelComboBox.removeAllItems();
        modelComboBox.setSelectedItem(settings.model);
        codexExecutableField.setText(settings.codexExecutable);
        codexModelField.setText(settings.codexModel);
        codexStatusLabel.setText(" ");
        promptArea.setText(settings.prompt);
        maxDiffField.setText(String.valueOf(settings.maxDiffCharacters));
        maxOutputField.setText(String.valueOf(settings.maxOutputTokens));
        timeoutField.setText(String.valueOf(settings.timeoutSeconds));
        updateProviderCard();
    }

    @Override
    public void disposeUIResources() {
        panel = null;
        providerComboBox = null;
        baseUrlField = null;
        apiKeyField = null;
        modelComboBox = null;
        fetchModelsButton = null;
        codexExecutableField = null;
        codexModelField = null;
        checkCodexButton = null;
        codexStatusLabel = null;
        providerCards = null;
        promptArea = null;
        maxDiffField = null;
        maxOutputField = null;
        timeoutField = null;
    }

    private static int parseInteger(String value, int fallback) {
        try {
            return Integer.parseInt(value.trim());
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private void fetchModels() {
        String baseUrl = baseUrlField.getText().trim();
        String apiKey = new String(apiKeyField.getPassword()).trim();
        int timeout = parseInteger(timeoutField.getText(), 45);
        if (baseUrl.isBlank() || apiKey.isBlank()) {
            Messages.showInfoMessage(panel, "请先填写接口地址和 API Key。", "Go Commit AI");
            return;
        }
        fetchModelsButton.setEnabled(false);
        fetchModelsButton.setText("获取中...");
        ProgressManager.getInstance().run(new Task.Backgroundable(null, "正在获取模型列表", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    List<String> models = new OpenAiCompatibleClient().listModels(
                            baseUrl,
                            apiKey,
                            Math.max(10, Math.min(timeout, 180)),
                            indicator
                    );
                    ApplicationManager.getApplication().invokeLater(() -> applyModels(models));
                } catch (Exception exception) {
                    String message = exception.getMessage() == null
                            ? exception.getClass().getSimpleName()
                            : exception.getMessage();
                    ApplicationManager.getApplication().invokeLater(() -> {
                        restoreFetchButton();
                        Messages.showErrorDialog(panel, message, "获取模型失败");
                    });
                }
            }
        });
    }

    private void checkCodex() {
        String executable = codexExecutableField.getText().trim();
        int timeout = parseInteger(timeoutField.getText(), 45);
        if (executable.isBlank()) {
            Messages.showInfoMessage(panel, "请填写 Codex 命令或完整路径。", "Go Commit AI");
            return;
        }
        checkCodexButton.setEnabled(false);
        checkCodexButton.setText("检测中...");
        codexStatusLabel.setText("正在检查 Codex CLI 和登录状态...");
        ProgressManager.getInstance().run(new Task.Backgroundable(null, "正在检测 Codex CLI", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    String status = new CodexCliClient().checkStatus(
                            executable,
                            Math.max(10, Math.min(timeout, 180)),
                            indicator
                    );
                    ApplicationManager.getApplication().invokeLater(() -> {
                        restoreCodexButton();
                        codexStatusLabel.setText("<html><font color='#2e7d32'>"
                                + escapeHtml(status).replace("\n", "<br>")
                                + "</font></html>");
                    });
                } catch (Exception exception) {
                    String message = exception.getMessage() == null
                            ? exception.getClass().getSimpleName()
                            : exception.getMessage();
                    ApplicationManager.getApplication().invokeLater(() -> {
                        restoreCodexButton();
                        codexStatusLabel.setText("<html><font color='#c62828'>检测失败</font></html>");
                        Messages.showErrorDialog(panel, message, "Codex 检测失败");
                    });
                }
            }
        });
    }

    private void applyModels(List<String> models) {
        if (modelComboBox == null) {
            return;
        }
        String current = selectedModel();
        modelComboBox.removeAllItems();
        for (String model : models) {
            modelComboBox.addItem(model);
        }
        if (!current.isBlank()) {
            modelComboBox.setSelectedItem(current);
        } else if (!models.isEmpty()) {
            modelComboBox.setSelectedIndex(0);
        }
        restoreFetchButton();
    }

    private void restoreFetchButton() {
        if (fetchModelsButton != null) {
            fetchModelsButton.setEnabled(true);
            fetchModelsButton.setText("获取模型");
        }
    }

    private void restoreCodexButton() {
        if (checkCodexButton != null) {
            checkCodexButton.setEnabled(true);
            checkCodexButton.setText("检测 Codex");
        }
    }

    private void updateProviderCard() {
        if (providerCards == null) {
            return;
        }
        ((CardLayout) providerCards.getLayout()).show(providerCards, selectedProvider());
    }

    private String selectedProvider() {
        Object item = providerComboBox == null ? null : providerComboBox.getSelectedItem();
        return CODEX_LABEL.equals(item)
                ? FastCommitSettings.PROVIDER_CODEX_CLI
                : FastCommitSettings.PROVIDER_OPENAI_COMPATIBLE;
    }

    private String selectedModel() {
        Object item = modelComboBox == null ? null : modelComboBox.getEditor().getItem();
        return item == null ? "" : item.toString().trim();
    }

    private static String escapeHtml(String value) {
        return value.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
