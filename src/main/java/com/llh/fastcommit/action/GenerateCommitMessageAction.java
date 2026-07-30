package com.llh.fastcommit.action;

import com.intellij.ide.ActivityTracker;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vcs.CommitMessageI;
import com.llh.fastcommit.git.CommitSelection;
import com.llh.fastcommit.git.DiffCollector;
import com.llh.fastcommit.llm.CodexCliClient;
import com.llh.fastcommit.llm.OpenAiCompatibleClient;
import com.llh.fastcommit.settings.FastCommitConfigurable;
import com.llh.fastcommit.settings.FastCommitSettings;
import com.llh.fastcommit.settings.SecretStore;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GenerateCommitMessageAction extends AnAction implements DumbAware {
    private static final String GENERATING_TEXT = "正在生成中...";
    private static final long MINIMUM_PLACEHOLDER_MILLIS = 350L;
    private static final Set<CommitMessageI> RUNNING =
            Collections.newSetFromMap(new WeakHashMap<>());
    private final DiffCollector diffCollector = new DiffCollector();
    private final OpenAiCompatibleClient apiClient = new OpenAiCompatibleClient();
    private final CodexCliClient codexClient = new CodexCliClient();

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.EDT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        CommitSelection selection = CommitSelection.from(event);
        boolean visible = event.getProject() != null && selection.getCommitMessage() != null;
        event.getPresentation().setVisible(visible);
        event.getPresentation().setEnabled(
                visible && selection.hasSelection() && !isRunning(selection.getCommitMessage())
        );
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        CommitSelection selection = CommitSelection.from(event);
        CommitMessageI commitMessage = selection.getCommitMessage();
        if (project == null || commitMessage == null || !selection.hasSelection()) {
            return;
        }
        FastCommitSettings settings = FastCommitSettings.getInstance();
        settings.normalize();
        String apiKey = SecretStore.getApiKey();
        if (!settings.usesCodexCli() && (settings.model.isBlank() || apiKey.isBlank())) {
            Messages.showInfoMessage(project, "请先配置模型名称和 API Key。", "Go Commit AI");
            ShowSettingsUtil.getInstance().showSettingsDialog(project, FastCommitConfigurable.class);
            return;
        }
        if (!markRunning(commitMessage)) {
            return;
        }
        String originalMessage = selection.getCurrentMessage();
        setCommitMessage(commitMessage, GENERATING_TEXT);
        long placeholderStartedAt = System.nanoTime();
        ProgressManager.getInstance().run(new Task.Backgroundable(project, "正在生成提交信息", true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    indicator.setIndeterminate(true);
                    String diff = diffCollector.collect(
                            project,
                            selection.getChanges(),
                            selection.getFiles(),
                            settings.maxDiffCharacters
                    );
                    indicator.checkCanceled();
                    StringBuilder streamed = new StringBuilder();
                    AtomicBoolean firstContent = new AtomicBoolean(true);
                    java.util.function.Consumer<String> onDelta = delta -> {
                        if (firstContent.compareAndSet(true, false)) {
                            keepPlaceholderVisible(placeholderStartedAt);
                        }
                        streamed.append(delta);
                        setCommitMessage(commitMessage, streamed.toString());
                    };
                    String generated = settings.usesCodexCli()
                            ? codexClient.generateStreaming(settings, diff, indicator, onDelta)
                            : apiClient.generateStreaming(settings, apiKey, diff, indicator, onDelta);
                    setCommitMessage(commitMessage, generated);
                } catch (Exception exception) {
                    setCommitMessage(commitMessage, originalMessage);
                    if (!indicator.isCanceled()) {
                        String message = exception.getMessage() == null
                                ? exception.getClass().getSimpleName()
                                : exception.getMessage();
                        ApplicationManager.getApplication().invokeLater(
                                () -> Messages.showErrorDialog(project, message, "生成提交信息失败")
                        );
                    }
                } finally {
                    unmarkRunning(commitMessage);
                    ActivityTracker.getInstance().inc();
                }
            }
        });
    }

    private static void setCommitMessage(CommitMessageI commitMessage, String value) {
        Runnable update = () -> ApplicationManager.getApplication().runWriteAction(
                () -> commitMessage.setCommitMessage(value)
        );
        if (ApplicationManager.getApplication().isDispatchThread()) {
            update.run();
        } else {
            ApplicationManager.getApplication().invokeLater(update);
        }
    }

    private static boolean markRunning(CommitMessageI commitMessage) {
        synchronized (RUNNING) {
            return RUNNING.add(commitMessage);
        }
    }

    private static void unmarkRunning(CommitMessageI commitMessage) {
        synchronized (RUNNING) {
            RUNNING.remove(commitMessage);
        }
    }

    private static boolean isRunning(CommitMessageI commitMessage) {
        synchronized (RUNNING) {
            return commitMessage != null && RUNNING.contains(commitMessage);
        }
    }

    private static void keepPlaceholderVisible(long startedAt) {
        long elapsed = System.nanoTime() - startedAt;
        long minimum = TimeUnit.MILLISECONDS.toNanos(MINIMUM_PLACEHOLDER_MILLIS);
        long remaining = minimum - elapsed;
        if (remaining <= 0L) {
            return;
        }
        try {
            TimeUnit.NANOSECONDS.sleep(remaining);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}
