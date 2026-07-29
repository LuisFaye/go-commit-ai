package com.llh.fastcommit.git;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class DiffTrimmerTest {
    @Test
    public void keepsSmallDiffUnchanged() {
        String diff = "diff --git a/A.java b/A.java\n--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-old\n+new";
        assertEquals(diff, DiffTrimmer.trim(diff, 1000));
    }

    @Test
    public void limitsLargeDiffAndKeepsHeaders() {
        StringBuilder diff = new StringBuilder("diff --git a/A.java b/A.java\n--- a/A.java\n+++ b/A.java\n@@ -1,100 +1,100 @@\n");
        for (int i = 0; i < 100; i++) {
            diff.append("-old").append(i).append('\n');
            diff.append("+new").append(i).append('\n');
        }
        String result = DiffTrimmer.trim(diff.toString(), 500);
        assertTrue(result.length() <= 500);
        assertTrue(result.contains("diff --git"));
        assertTrue(result.contains("@@"));
    }
}
