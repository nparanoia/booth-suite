package com.booth.agent.knowledge;

import java.util.ArrayList;
import java.util.List;

/** 入库和查询用同一套向量。维度必须和 pgvector 列一致。 */
public interface TextEmbedder {

    int DIMENSION = 256;

    float[] embed(String text);

    /** 批量生成向量，减少入库时的网络往返。 */
    default List<float[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embed(text));
        }
        return vectors;
    }

    String name();
}
