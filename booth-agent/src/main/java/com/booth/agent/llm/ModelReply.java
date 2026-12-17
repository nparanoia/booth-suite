package com.booth.agent.llm;

import java.util.List;

public record ModelReply(String content, List<RequestedTool> toolCalls, String reasoningContent) {
    public ModelReply {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public ModelReply(String content, List<RequestedTool> toolCalls) {
        this(content, toolCalls, null);
    }
}
