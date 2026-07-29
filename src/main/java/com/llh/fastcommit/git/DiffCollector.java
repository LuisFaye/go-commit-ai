package com.llh.fastcommit.git;

import com.intellij.openapi.diff.impl.patch.FilePatch;
import com.intellij.openapi.diff.impl.patch.IdeaTextPatchBuilder;
import com.intellij.openapi.diff.impl.patch.UnifiedDiffWriter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.Change;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class DiffCollector {
    private static final int MAX_UNVERSIONED_FILE_CHARACTERS = 2000;

    public String collect(
            @NotNull Project project,
            @NotNull Collection<Change> changes,
            @NotNull Collection<File> files,
            int maxCharacters
    ) throws Exception {
        String basePath = project.getBasePath();
        if (basePath == null || basePath.isBlank()) {
            throw new IllegalStateException("无法确定项目目录");
        }
        Path root = Path.of(basePath).toAbsolutePath().normalize();
        String trackedDiff = buildTrackedDiff(project, changes, root);
        String unversioned = buildUnversionedFiles(changes, files, root);
        String combined = combine(trackedDiff, unversioned);
        if (combined.isBlank()) {
            throw new IllegalStateException("没有可发送的文本变更");
        }
        return DiffTrimmer.trim(combined, maxCharacters);
    }

    private static String buildTrackedDiff(
            Project project,
            Collection<Change> changes,
            Path root
    ) throws Exception {
        if (changes.isEmpty()) {
            return "";
        }
        List<FilePatch> patches = IdeaTextPatchBuilder.buildPatch(project, changes, root, false, false);
        StringWriter writer = new StringWriter();
        UnifiedDiffWriter.write(project, root, patches, writer, "\n", null, null);
        return writer.toString().trim();
    }

    private static String buildUnversionedFiles(
            Collection<Change> changes,
            Collection<File> files,
            Path root
    ) {
        Set<Path> tracked = new HashSet<>();
        for (Change change : changes) {
            if (change.getBeforeRevision() != null) {
                tracked.add(change.getBeforeRevision().getFile().getIOFile().toPath().toAbsolutePath().normalize());
            }
            if (change.getAfterRevision() != null) {
                tracked.add(change.getAfterRevision().getFile().getIOFile().toPath().toAbsolutePath().normalize());
            }
        }
        StringBuilder result = new StringBuilder();
        for (File file : files) {
            Path path = file.toPath().toAbsolutePath().normalize();
            if (tracked.contains(path) || !Files.isRegularFile(path)) {
                continue;
            }
            String content = readText(path);
            if (content == null) {
                continue;
            }
            if (!result.isEmpty()) {
                result.append("\n\n");
            }
            String displayPath;
            try {
                displayPath = root.relativize(path).toString().replace('\\', '/');
            } catch (RuntimeException ignored) {
                displayPath = path.toString();
            }
            result.append("未跟踪文件：").append(displayPath).append('\n');
            result.append(content, 0, Math.min(content.length(), MAX_UNVERSIONED_FILE_CHARACTERS));
            if (content.length() > MAX_UNVERSIONED_FILE_CHARACTERS) {
                result.append("\n...[文件内容已截断]");
            }
        }
        return result.toString();
    }

    private static String readText(Path path) {
        try (InputStream input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(MAX_UNVERSIONED_FILE_CHARACTERS * 4 + 1);
            int sample = Math.min(bytes.length, 2048);
            for (int i = 0; i < sample; i++) {
                if (bytes[i] == 0) {
                    return null;
                }
            }
            String text = new String(bytes, StandardCharsets.UTF_8);
            return text.substring(0, Math.min(text.length(), MAX_UNVERSIONED_FILE_CHARACTERS + 1));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String combine(String trackedDiff, String unversioned) {
        if (trackedDiff.isBlank()) {
            return unversioned;
        }
        if (unversioned.isBlank()) {
            return trackedDiff;
        }
        return trackedDiff + "\n\n" + unversioned;
    }
}
