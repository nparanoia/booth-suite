package com.booth.agent.knowledge;

import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

public final class MarkdownChunker {

    private MarkdownChunker() {
    }

    public static List<Chunk> split(String source, String markdown) {
        String normalized = markdown == null ? "" : markdown.replace("\r\n", "\n");
        List<Chunk> chunks = new ArrayList<>();
        String h1 = null;
        String h2 = null;
        String heading = "";
        String parentHeading = null;
        StringBuilder body = new StringBuilder();
        boolean opened = false;
        for (String line : normalized.split("\n", -1)) {
            if (line.startsWith("#")) {
                if (opened) {
                    add(chunks, source, heading, body, parentHeading);
                }
                int level = headingLevel(line);
                String text = line.replaceFirst("^#+\\s*", "").trim();
                if (level == 1) {
                    h1 = text;
                    h2 = null;
                    parentHeading = null;
                } else if (level == 2) {
                    h2 = text;
                    parentHeading = h1;
                } else {
                    parentHeading = joinParents(h1, h2);
                }
                heading = text;
                body = new StringBuilder();
                opened = true;
            } else if (opened) {
                body.append(line).append('\n');
            }
        }
        if (opened) {
            add(chunks, source, heading, body, parentHeading);
        }
        return chunks;
    }

    private static int headingLevel(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == '#') {
            i++;
        }
        return i;
    }

    private static String joinParents(String h1, String h2) {
        if (StringUtils.hasText(h1) && StringUtils.hasText(h2)) {
            return h1 + " / " + h2;
        }
        return StringUtils.hasText(h2) ? h2 : h1;
    }

    private static void add(List<Chunk> chunks, String source, String heading, StringBuilder body, String parentHeading) {
        String content = body.toString().trim();
        if (heading.isBlank() || content.isBlank()) {
            return;
        }
        chunks.add(new Chunk(source, heading, content, parentHeading));
    }

    public record Chunk(String source, String heading, String content, String parentHeading) {
        public Chunk(String source, String heading, String content) {
            this(source, heading, content, null);
        }

        public String textForEmbedding() {
            StringBuilder sb = new StringBuilder();
            if (StringUtils.hasText(parentHeading)) {
                sb.append(parentHeading.trim()).append('\n');
            }
            sb.append(heading == null ? "" : heading).append('\n').append(content == null ? "" : content);
            return sb.toString();
        }
    }
}
