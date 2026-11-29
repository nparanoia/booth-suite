package com.booth.agent.knowledge;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 向量召回与短语召回的倒数排名融合（RRF，k=60）。
 * 只有至少一侧达到阈值时才进入融合排序，防止无关问题误命中。
 */
public final class KnowledgeRank {

    public static final int RRF_K = 60;

    private KnowledgeRank() {
    }

    public static List<String> phrases(String question) {
        String compact = compact(question);
        List<String> longer = new ArrayList<>();
        List<String> fours = new ArrayList<>();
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
        longer.addAll(fours);
        return longer;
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
        List<Candidate> ranked = rankByRrf(candidates, phraseMin, vectorMin);
        if (ranked.isEmpty()) {
            return List.of();
        }
        int limit = Math.max(1, topK);
        return ranked.size() <= limit ? ranked : List.copyOf(ranked.subList(0, limit));
    }

    /** 保留阈值拒答保护：至少命中 phraseMin 或达到 vectorMin 才参与 RRF 融合排序。 */
    public static List<Candidate> rankByRrf(List<Candidate> candidates, int phraseMin, double vectorMin) {
        if (candidates == null || candidates.isEmpty()) {
            return List.of();
        }
        Map<String, Candidate> unique = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            unique.merge(candidateKey(candidate), candidate,
                    (left, right) -> left.phraseHits() > right.phraseHits()
                            || (left.phraseHits() == right.phraseHits() && left.cosine() >= right.cosine())
                            ? left : right);
        }
        List<Candidate> pool = List.copyOf(unique.values());
        List<Candidate> qualified = pool.stream()
                .filter(c -> c.phraseHits() >= phraseMin || c.cosine() >= vectorMin)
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

    private static String candidateKey(Candidate c) {
        return c.source() + "\0" + c.heading();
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
