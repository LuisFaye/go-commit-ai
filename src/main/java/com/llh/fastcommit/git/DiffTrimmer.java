package com.llh.fastcommit.git;

import org.jetbrains.annotations.NotNull;

public final class DiffTrimmer {
    private static final int MAX_CHANGED_LINES_PER_HUNK = 20;
    private static final int MAX_CONTEXT_LINES_PER_HUNK = 2;

    private DiffTrimmer() {
    }

    public static String trim(@NotNull String diff, int maxCharacters) {
        if (diff.length() <= maxCharacters) {
            return diff;
        }
        StringBuilder result = new StringBuilder();
        int changedLines = 0;
        int contextLines = 0;
        int omittedLines = 0;
        for (String line : diff.split("\\R")) {
            boolean hunk = line.startsWith("@@");
            if (hunk) {
                changedLines = 0;
                contextLines = 0;
            }
            boolean include = isHeader(line) || hunk;
            if (!include && (line.startsWith("+") || line.startsWith("-"))) {
                include = changedLines++ < MAX_CHANGED_LINES_PER_HUNK;
            } else if (!include && line.startsWith(" ")) {
                include = contextLines++ < MAX_CONTEXT_LINES_PER_HUNK;
            }
            if (!include) {
                omittedLines++;
                continue;
            }
            if (result.length() + line.length() + 1 > maxCharacters) {
                omittedLines++;
                break;
            }
            if (!result.isEmpty()) {
                result.append('\n');
            }
            result.append(line);
        }
        String suffix = "\n...[已省略部分 Diff，共 " + omittedLines + " 行]";
        if (result.length() + suffix.length() <= maxCharacters) {
            result.append(suffix);
        }
        return result.toString();
    }

    private static boolean isHeader(String line) {
        return line.startsWith("diff --git ")
                || line.startsWith("index ")
                || line.startsWith("--- ")
                || line.startsWith("+++ ")
                || line.startsWith("new file mode ")
                || line.startsWith("deleted file mode ")
                || line.startsWith("rename from ")
                || line.startsWith("rename to ")
                || line.startsWith("未跟踪文件：");
    }
}
