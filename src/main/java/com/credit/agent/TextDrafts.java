package com.credit.agent;

import java.util.*;

/** 稿件可用性判断：只要有一份可交付的正文，就不应退化成受限稿。 */
final class TextDrafts {
    private TextDrafts() {}

    /** 候选稿件：错误数越少、章节覆盖越完整，越适合作为交付正文。 */
    public record Candidate(String markdown, int errors, String reason) {
        public Candidate(String markdown,int errors) { this(markdown,errors,""); }
    }

    /** 从候选中选最优稿：先按错误数，再按章节覆盖数。 */
    static Candidate best(List<Candidate> candidates) {
        return candidates.stream()
                .filter(c->usable(c.markdown()))
                .max(Comparator.comparingInt((Candidate c)->-c.errors())
                        .thenComparingInt(c->sections(c.markdown())))
                .orElse(null);
    }

    /** 报告是否有实质正文：主标题之外，至少一行非标题、非分隔、非占位的内容。 */
    static boolean usable(String markdown) {
        if (markdown == null || markdown.isBlank()) return false;
        return markdown.lines().map(String::strip)
                .anyMatch(line -> !line.isEmpty() && !line.startsWith("#")
                        && !line.matches("[| :*\\-—]+") && line.length() >= 8);
    }

    /** 完整报告：以主标题开头，且至少两个二级章节。 */
    static boolean complete(String markdown) {
        if (!usable(markdown) || !markdown.strip().startsWith("# ")) return false;
        return markdown.lines().filter(line -> line.matches("^##\\h+.*")).count() >= 2;
    }

    /** 章节覆盖数：以二级标题计，用于同错误数时比较哪份稿件更完整。 */
    static int sections(String markdown) {
        if (markdown == null) return 0;
        return (int) markdown.lines().filter(line -> line.matches("^##\\h+.*")).count();
    }
}
