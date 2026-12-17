package com.booth.agent.knowledge;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 向量召回与短语召回的倒数排名融合（RRF，k=60）。
 * 只有至少一侧达到阈值时才进入融合排序，防止无关问题误命中。
 */
public final class KnowledgeRank {

    public static final int RRF_K = 60;

    /** 2~3 字高频业务实体短词（排除“退货/怎么退/政策/发票”等泛词，防止越界短问误命中）。 */
    private static final List<String> DOMAIN_TERMS = List.of(
            "运费险", "价保", "保价", "开发票", "电子票", "增值税", "三包", "保修",
            "秒杀", "抢购", "限购", "特价", "优惠券", "积分", "原路退", "破损", "丢件", "补发", "漏发",
            "发错货", "改地址", "无理由", "换货"
    );

    /** 超出自营商城范围的业务实体词：仅当命中文档也明确提及该实体时才允许召回，避免语义误召回。 */
    private static final List<String> SCOPE_ENTITIES = List.of(
            "海外仓", "跨境", "直邮", "清关", "关税",
            "线下门店", "实体门店", "实体店", "自提",
            "批发", "代理", "多开", "虚开"
    );

    private static final int MIN_VECTOR_ONLY_QUERY_LEN = 4;

    private KnowledgeRank() {
    }

    public static List<String> phrases(String question) {
        String compact = compact(question);
        Set<String> longer = new LinkedHashSet<>();
        Set<String> fours = new LinkedHashSet<>();
        for (int length = Math.min(8, compact.length()); length >= 4; length--) {
            for (int start = 0; start + length <= compact.length(); start++) {
                String phrase = compact.substring(start, start + length);
                if (length == 4) {
                    if (fours.size() < 24) {
                        fours.add(phrase);
                    }
                } else if (longer.size() < 16) {
                    longer.add(phrase);
                }
            }
        }
        Set<String> merged = new LinkedHashSet<>(longer);
        merged.addAll(fours);
        for (String term : DOMAIN_TERMS) {
            if (compact.contains(term)) {
                merged.add(term);
            }
        }
        return List.copyOf(merged);
    }

    public static int phraseHits(String question, String heading, String content) {
        String haystack = compact((heading == null ? "" : heading) + (content == null ? "" : content));
        int hits = 0;
        for (String phrase : phrases(question)) {
            if (haystack.contains(phrase)) {
                hits++;
            }
        }
        return hits;
    }

    static String compact(String text) {
        if (text == null) {
            return "";
        }
        return text.replaceAll("[\\p{P}\\s]+", "");
    }

    public static Pick pick(List<Candidate> candidates, int phraseMin, double vectorMin) {
        List<Candidate> ranked = rankByRrf(candidates, phraseMin, vectorMin);
        return ranked.isEmpty() ? Pick.miss() : Pick.hit(ranked.get(0));
    }

    public static List<Candidate> pickTopK(List<Candidate> candidates, int phraseMin, double vectorMin, int topK) {
        return pickTopK(null, candidates, phraseMin, vectorMin, topK);
    }

    public static List<Candidate> pickTopK(String question, List<Candidate> candidates, int phraseMin, double vectorMin, int topK) {
        List<Candidate> ranked = rankByRrf(question, candidates, phraseMin, vectorMin);
        if (ranked.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(1, topK);
        return ranked.size() <= limit ? ranked : List.copyOf(ranked.subList(0, limit));
    }

    public static List<Candidate> rankByRrf(List<Candidate> candidates, int phraseMin, double vectorMin) {
        return rankByRrf(null, candidates, phraseMin, vectorMin);
    }

    /** 保留阈值拒答、过短问句及越界实体一致性校验：至少命中 phraseMin 或达到 vectorMin 才参与 RRF 融合排序。 */
    public static List<Candidate> rankByRrf(String question, List<Candidate> candidates, int phraseMin, double vectorMin) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        String compactQuestion = compact(question);
        List<String> requiredEntities = missingSensitiveEntities(compactQuestion);
        boolean shortQuery = question != null && compactQuestion.length() < MIN_VECTOR_ONLY_QUERY_LEN;

        Map<String, Candidate> unique = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            if (!isEntityGrounded(candidate, requiredEntities)) {
                continue;
            }
            unique.merge(candidateKey(candidate), candidate,
                    (left, right) -> left.phraseHits() > right.phraseHits()
                            || (left.phraseHits() == right.phraseHits() && left.cosine() >= right.cosine())
                            ? left : right);
        }
        List<Candidate> pool = List.copyOf(unique.values());
        List<Candidate> qualified = pool.stream()
                .filter(c -> c.phraseHits() >= phraseMin || (!shortQuery && c.cosine() >= vectorMin))
                .toList();
        if (qualified.isEmpty()) {
            return List.of();
        }

        Map<String, Integer> vectorRanks = new LinkedHashMap<>();
        List<Candidate> byVector = new ArrayList<>(pool);
        byVector.sort(Comparator.comparingDouble(Candidate::cosine).reversed()
                .thenComparing(Comparator.comparingInt(Candidate::phraseHits).reversed()));
        for (int i = 0; i < byVector.size(); i++) {
            vectorRanks.put(candidateKey(byVector.get(i)), i + 1);
        }

        Map<String, Integer> phraseRanks = new LinkedHashMap<>();
        List<Candidate> byPhrase = pool.stream()
                .filter(c -> c.phraseHits() > 0)
                .sorted(Comparator.comparingInt(Candidate::phraseHits).reversed()
                        .thenComparing(Comparator.comparingDouble(Candidate::cosine).reversed()))
                .toList();
        for (int i = 0; i < byPhrase.size(); i++) {
            phraseRanks.put(candidateKey(byPhrase.get(i)), i + 1);
        }

        Map<String, Double> rrfScores = new LinkedHashMap<>();
        for (Candidate c : qualified) {
            String key = candidateKey(c);
            double score = 1.0 / (RRF_K + vectorRanks.get(key));
            Integer pRank = phraseRanks.get(key);
            if (pRank != null) {
                score += 1.0 / (RRF_K + pRank);
            }
            rrfScores.put(key, score);
        }

        List<Candidate> ranked = new ArrayList<>(qualified);
        ranked.sort((left, right) -> {
            int cmp = Double.compare(rrfScores.get(candidateKey(right)), rrfScores.get(candidateKey(left)));
            if (cmp != 0) {
                return cmp;
            }
            cmp = Integer.compare(right.phraseHits(), left.phraseHits());
            if (cmp != 0) {
                return cmp;
            }
            return Double.compare(right.cosine(), left.cosine());
        });
        return List.copyOf(ranked);
    }

    static String candidateKey(Candidate c) {
        return c.source() + "\0" + c.heading() + "\0" + contentDigest(c.content());
    }

    static String contentDigest(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static List<String> missingSensitiveEntities(String compactQuestion) {
        if (compactQuestion.isEmpty()) {
            return List.of();
        }
        List<String> matched = new ArrayList<>();
        for (String entity : SCOPE_ENTITIES) {
            if (compactQuestion.contains(entity)) {
                matched.add(entity);
            }
        }
        return matched;
    }

    private static boolean isEntityGrounded(Candidate candidate, List<String> requiredEntities) {
        if (requiredEntities.isEmpty()) {
            return true;
        }
        String docText = compact((candidate.heading() == null ? "" : candidate.heading())
                + (candidate.content() == null ? "" : candidate.content()));
        for (String entity : requiredEntities) {
            if (!docText.contains(entity)) {
                return false;
            }
        }
        return true;
    }

    public record Candidate(String source, String heading, String content, double cosine, int phraseHits) {
    }

    public record Pick(boolean hit, Candidate candidate) {
        static Pick miss() {
            return new Pick(false, null);
        }

        static Pick hit(Candidate candidate) {
            return new Pick(true, candidate);
        }
    }
}
