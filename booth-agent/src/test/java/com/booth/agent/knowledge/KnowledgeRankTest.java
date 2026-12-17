package com.booth.agent.knowledge;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KnowledgeRankTest {

    private static final String POLICY = """
            # 退换货政策

            ## 七天无理由退货

            已签收的商品，自签收之日起 7 天内，可申请七天无理由退货。商品需未使用、附件齐全、不影响二次销售。

            ## 质量问题退货

            收到商品存在质量问题，可在签收后 15 天内申请退货或换货。
            """;

    @Test
    void sevenDayQuestionHitsByPhraseWhileUnknownPolicyDoesNot() {
        List<MarkdownChunker.Chunk> chunks = MarkdownChunker.split("return-policy.md", POLICY);
        MarkdownChunker.Chunk seven = chunks.stream()
                .filter(chunk -> chunk.heading().contains("七天无理由"))
                .findFirst()
                .orElseThrow();

        assertTrue(KnowledgeRank.phraseHits("七天无理由怎么退", seven.heading(), seven.content()) >= 1);
        assertTrue(KnowledgeRank.phraseHits("7 天无理由怎么退", seven.heading(), seven.content()) >= 1);
        assertEquals(0, KnowledgeRank.phraseHits("怎么退", seven.heading(), seven.content()));
        assertEquals(0, KnowledgeRank.phraseHits("退货政策里的海外仓怎么退", seven.heading(), seven.content()));
        assertTrue(KnowledgeRank.phrases("退货政策 内部备忘").contains("内部备忘"));

        NgramEmbedder embedder = new NgramEmbedder();
        float[] sevenVector = embedder.embed(seven.heading() + "\n" + seven.content());
        double asked = embedder.cosine(embedder.embed("七天无理由怎么退"), sevenVector);
        double overseas = embedder.cosine(embedder.embed("退货政策里的海外仓怎么退"), sevenVector);
        double shortQuestion = embedder.cosine(embedder.embed("怎么退"), sevenVector);
        assertTrue(asked > overseas, "七天 " + asked + " 海外仓 " + overseas);
        assertTrue(overseas < 0.72, "海外仓余弦 " + overseas + " 不能达到向量阈值");
        assertTrue(shortQuestion < 0.72, "怎么退余弦 " + shortQuestion + " 不能达到向量阈值");
    }

    @Test
    void rrfFusesVectorAndPhraseRanksAndRefusesBelowThreshold() {
        KnowledgeRank.Candidate strongVectorWeakPhrase = new KnowledgeRank.Candidate(
                "a.md", "纯向量高分", "content", 0.92, 0);
        KnowledgeRank.Candidate strongPhraseWeakVector = new KnowledgeRank.Candidate(
                "b.md", "纯短语高分", "content", 0.40, 3);
        KnowledgeRank.Candidate balancedBoth = new KnowledgeRank.Candidate(
                "c.md", "双路稳定靠前", "content", 0.88, 2);
        KnowledgeRank.Candidate belowThreshold = new KnowledgeRank.Candidate(
                "d.md", "双低拒答", "content", 0.50, 0);

        List<KnowledgeRank.Candidate> all = List.of(
                strongVectorWeakPhrase, strongPhraseWeakVector, balancedBoth, belowThreshold);

        KnowledgeRank.Pick pick = KnowledgeRank.pick(all, 1, 0.72);
        assertTrue(pick.hit());
        assertEquals("c.md", pick.candidate().source());

        List<KnowledgeRank.Candidate> top2 = KnowledgeRank.pickTopK(all, 1, 0.72, 2);
        assertEquals(2, top2.size());
        assertEquals("c.md", top2.get(0).source());
        assertTrue(top2.stream().noneMatch(c -> "d.md".equals(c.source())));

        assertTrue(!KnowledgeRank.pick(List.of(belowThreshold), 1, 0.72).hit());
        assertTrue(KnowledgeRank.pickTopK(List.of(belowThreshold), 1, 0.72, 3).isEmpty());
    }

    @Test
    void includesShortSpecificDomainTermsWhileRefusingGenericShortQuestions() {
        List<String> freight = KnowledgeRank.phrases("运费险");
        List<String> invoice = KnowledgeRank.phrases("开发票");
        assertTrue(freight.contains("运费险"));
        assertTrue(invoice.contains("开发票"));
        assertTrue(KnowledgeRank.phrases("怎么退").isEmpty());
        assertFalse(KnowledgeRank.phrases("能帮我把发票金额多开一点报销吗").contains("发票"));
        assertEquals(0, KnowledgeRank.phraseHits("退货政策里的海外仓怎么退", "七天无理由退货", POLICY));

        List<String> seckillTerms = KnowledgeRank.phrases("抢购特价活动每个人最多买几件");
        assertTrue(seckillTerms.contains("抢购"));
        assertTrue(seckillTerms.contains("特价"));
        String seckillHeading = "秒杀资格与单人限购";
        String seckillBody = "限时秒杀活动开放抢购，设有单人限购件数，抢购特价商品不与满减叠加。";
        assertTrue(KnowledgeRank.phraseHits("抢购特价活动每个人最多买几件", seckillHeading, seckillBody) >= 1);
    }

    @Test
    void sameSourceAndHeadingWithDifferentContentDoNotCollide() {
        KnowledgeRank.Candidate first = new KnowledgeRank.Candidate("a.md", "常见说明", "内容A", 0.85, 1);
        KnowledgeRank.Candidate second = new KnowledgeRank.Candidate("a.md", "常见说明", "内容B", 0.80, 1);
        List<KnowledgeRank.Candidate> ranked = KnowledgeRank.pickTopK(List.of(first, second), 1, 0.72, 5);
        assertEquals(2, ranked.size());
    }

    @Test
    void entityGroundingRejectsOutOfScopeVectorFalsePositivesAndTooShortQueries() {
        KnowledgeRank.Candidate domesticReturn = new KnowledgeRank.Candidate(
                "return-policy.md", "七天无理由退货", "已签收的商品自签收之日起7天内可申请退货。", 0.74, 0);
        assertTrue(KnowledgeRank.pickTopK("退货政策里的海外仓怎么退", List.of(domesticReturn), 1, 0.70, 3).isEmpty());
        assertTrue(KnowledgeRank.pickTopK("怎么退", List.of(domesticReturn), 1, 0.70, 3).isEmpty());

        KnowledgeRank.Candidate overseasReturn = new KnowledgeRank.Candidate(
                "overseas.md", "海外仓退货", "支持退回海外仓。", 0.74, 1);
        assertEquals(1, KnowledgeRank.pickTopK("退货政策里的海外仓怎么退", List.of(overseasReturn), 1, 0.70, 3).size());
    }
}
