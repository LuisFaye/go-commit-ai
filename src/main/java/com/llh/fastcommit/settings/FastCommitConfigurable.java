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
import com.llh.fastcommit.llm.OpenAiCompatibleClient;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;

public final class FastCommitConfigurable implements Configurable {
    private JBTextField baseUrlField;
    private JBPasswordField apiKeyField;
    private ComboBox<String> modelComboBox;
    private JButton fetchModelsButton;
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
        baseUrlField = new JBTextField();
        apiKeyField = new JBPasswordField();
        modelComboBox = new ComboBox<>();
        modelComboBox.setEditable(true);
        fetchModelsButton = new JButton("获取模型");
        fetchModelsButton.addActionListener(event -> fetchModels());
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

        JPanel form = FormBuilder.createFormBuilder()
                .addLabeledComponent("接口地址：", baseUrlField)
                .addLabeledComponent("API Key：", apiKeyField)
                .addLabeledComponent("模型名称：", modelPanel)
                .addLabeledComponent("生成规则：", new JBScrollPane(promptArea))
                .addLabeledComponent("最大 Diff 字符数：", maxDiffField)
                .addLabeledComponent("最大输出 Token：", maxOutputField)
                .addLabeledComponent("超时时间（秒）：", timeoutField)
                .addComponent(new JBLabel("只会发送 Commit 面板中勾选的变更；API Key 使用 JetBrains PasswordSafe 保存。"))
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
        return !Objects.equals(baseUrlField.getText().trim(), settings.baseUrl)
                || !Objects.equals(new String(apiKeyField.getPassword()).trim(), SecretStore.getApiKey())
                || !Objects.equals(selectedModel(), settings.model)
                || !Objects.equals(promptArea.getText().trim(), settings.prompt)
                || parseInteger(maxDiffField.getText(), settings.maxDiffCharacters) != settings.maxDiffCharacters
                || parseInteger(maxOutputField.getText(), settings.maxOutputTokens) != settings.maxOutputTokens
                || parseInteger(timeoutField.getText(), settings.timeoutSeconds) != settings.timeoutSeconds;
    }

    @Override
    public void apply() {
        FastCommitSettings settings = FastCommitSettings.getInstance();
        settings.baseUrl = baseUrlField.getText();
        settings.model = selectedModel();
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
        baseUrlField.setText(settings.baseUrl);
        apiKeyField.setText(SecretStore.getApiKey());
        modelComboBox.removeAllItems();
        modelComboBox.setSelectedItem(settings.model);
        promptArea.setText(settings.prompt);
        maxDiffField.setText(String.valueOf(settings.maxDiffCharacters));
        maxOutputField.setText(String.valueOf(settings.maxOutputTokens));
        timeoutField.setText(String.valueOf(settings.timeoutSeconds));
    }

    @Override
    public void disposeUIResources() {
        panel = null;
        baseUrlField = null;
        apiKeyField = null;
        modelComboBox = null;
        fetchModelsButton = null;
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

    private String selectedModel() {
        Object item = modelComboBox == null ? null : modelComboBox.getEditor().getItem();
        return item == null ? "" : item.toString().trim();
    }
}
