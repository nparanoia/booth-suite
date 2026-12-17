package com.booth.agent.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MarkdownChunkerTest {

    @Test
    void preservesExactHeadingAndRecordsParentHierarchyForEmbedding() {
        String md = """
                # 退换货政策

                ## 七天无理由退货

                已签收 7 天内可退。

                ### 运费谁出

                买家自理。
                """;
        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.split("return-policy.md", md);
        assertEquals(2, chunks.size());

        MarkdownChunker.Chunk h2 = chunks.get(0);
        assertEquals("七天无理由退货", h2.heading());
        assertEquals("退换货政策", h2.parentHeading());
        assertTrue(h2.textForEmbedding().startsWith("退换货政策\n七天无理由退货\n"));

        MarkdownChunker.Chunk h3 = chunks.get(1);
        assertEquals("运费谁出", h3.heading());
        assertEquals("退换货政策 / 七天无理由退货", h3.parentHeading());
        assertTrue(h3.textForEmbedding().contains("退换货政策 / 七天无理由退货"));

        MarkdownChunker.Chunk top = new MarkdownChunker.Chunk("x.md", "顶层标题", "正文");
        assertNull(top.parentHeading());
        assertEquals("顶层标题\n正文", top.textForEmbedding());
    }
}
