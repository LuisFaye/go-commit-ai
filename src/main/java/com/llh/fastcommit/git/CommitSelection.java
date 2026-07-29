package com.llh.fastcommit.git;

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.vcs.CheckinProjectPanel;
import com.intellij.openapi.vcs.CommitMessageI;
import com.intellij.openapi.vcs.VcsDataKeys;
import com.intellij.openapi.vcs.changes.Change;
import com.intellij.openapi.vcs.ui.Refreshable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.Collection;
import java.util.Collections;

public final class CommitSelection {
    private final CommitMessageI commitMessage;
    private final Collection<Change> changes;
    private final Collection<File> files;
    private final String currentMessage;

    private CommitSelection(
            @Nullable CommitMessageI commitMessage,
            @NotNull Collection<Change> changes,
            @NotNull Collection<File> files,
            @NotNull String currentMessage
    ) {
        this.commitMessage = commitMessage;
        this.changes = changes;
        this.files = files;
        this.currentMessage = currentMessage;
    }

    public static CommitSelection from(@Nullable AnActionEvent event) {
        if (event == null) {
            return empty();
        }
        Refreshable refreshable = Refreshable.PANEL_KEY.getData(event.getDataContext());
        CheckinProjectPanel panel = refreshable instanceof CheckinProjectPanel
                ? (CheckinProjectPanel) refreshable
                : null;
        CommitMessageI message = refreshable instanceof CommitMessageI
                ? (CommitMessageI) refreshable
                : VcsDataKeys.COMMIT_MESSAGE_CONTROL.getData(event.getDataContext());
        if (panel == null) {
            return new CommitSelection(message, Collections.emptyList(), Collections.emptyList(), "");
        }
        String currentMessage = panel.getCommitMessage();
        return new CommitSelection(
                message,
                panel.getSelectedChanges(),
                panel.getFiles(),
                currentMessage == null ? "" : currentMessage
        );
    }

    private static CommitSelection empty() {
        return new CommitSelection(null, Collections.emptyList(), Collections.emptyList(), "");
    }

    public @Nullable CommitMessageI getCommitMessage() {
        return commitMessage;
    }

    public @NotNull Collection<Change> getChanges() {
        return changes;
    }

    public @NotNull Collection<File> getFiles() {
        return files;
    }

    public @NotNull String getCurrentMessage() {
        return currentMessage;
    }

    public boolean hasSelection() {
        return !changes.isEmpty() || !files.isEmpty();
    }
}
