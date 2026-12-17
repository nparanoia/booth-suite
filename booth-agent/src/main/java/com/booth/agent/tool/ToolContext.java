package com.booth.agent.tool;

public final class ToolContext {

    private final String memberToken;
    private final String memberKey;
    private final String conversationId;
    private final String message;
    private final RunSignal run;
    private final ToolEvents events;

    public ToolContext(String memberToken, String conversationId, String message) {
        this(memberToken, memberToken, conversationId, message, RunSignal.NONE, ToolEvents.QUIET);
    }

    public ToolContext(String memberToken, String conversationId, String message, RunSignal run, ToolEvents events) {
        this(memberToken, memberToken, conversationId, message, run, events);
    }

    public ToolContext(String memberToken, String memberKey, String conversationId, String message,
                       RunSignal run, ToolEvents events) {
        this.memberToken = memberToken;
        this.memberKey = memberKey == null || memberKey.isBlank() ? memberToken : memberKey;
        this.conversationId = conversationId;
        this.message = message;
        this.run = run == null ? RunSignal.NONE : run;
        this.events = events == null ? ToolEvents.QUIET : events;
    }

    public String memberToken() {
        return memberToken;
    }

    public String memberKey() {
        return memberKey;
    }

    public String conversationId() {
        return conversationId;
    }

    public String message() {
        return message;
    }

    public RunSignal run() {
        return run;
    }

    public ToolEvents events() {
        return events;
    }
}
