package com.booth.agent;

import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.support.Props;
import com.booth.agent.tool.AgentTool;
import com.booth.agent.tool.RunSignal;
import com.booth.agent.tool.Schemas;
import com.booth.agent.tool.StepLog;
import com.booth.agent.tool.ToolContext;
import com.booth.agent.tool.ToolEvents;
import com.booth.agent.tool.ToolExecutor;
import com.booth.agent.tool.ToolRegistry;
import com.booth.agent.tool.ToolResult;
import com.booth.agent.tool.TurnGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolParamHygieneTest {

    @Test
    void stripsUndeclaredAndBlankOptionalFieldsBeforeExecuteAndDedup() {
        AtomicReference<Map<String, Object>> executedArgs = new AtomicReference<>();
        AgentTool tool = new AgentTool() {
            @Override
            public String name() {
                return "demo_query";
            }

            @Override
            public String description() {
                return "demo";
            }

            @Override
            public Map<String, Object> jsonSchema() {
                Map<String, Object> props = new HashMap<>();
                props.put("orderSn", Schemas.string("订单号"));
                props.put("reason", Schemas.string("可选原因"));
                return Schemas.object(props, List.of("orderSn"));
            }

            @Override
            public List<String> signatureKeys() {
                return List.of("orderSn", "reason");
            }

            @Override
            public String validate(Map<String, Object> args) {
                Object sn = args.get("orderSn");
                if (!(sn instanceof String s) || s.isBlank()) {
                    return "orderSn required";
                }
                return null;
            }

            @Override
            public ToolResult execute(ToolContext context, Map<String, Object> args) {
                executedArgs.set(args);
                if ("FAIL_ORDER".equals(args.get("orderSn"))) {
                    throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40401, "未找到订单");
                }
                return new ToolResult("ok", null, List.of());
            }
        };

        ToolExecutor executor = new ToolExecutor(new ToolRegistry(List.of(tool)), new ObjectMapper(), Props.llm());
        ToolContext ctx = new ToolContext("tok", "mem", "conv-hygiene", "查订单", RunSignal.NONE, ToolEvents.QUIET);

        Map<String, Object> dirtyArgs = new HashMap<>();
        dirtyArgs.put("orderSn", "ORDER_1");
        dirtyArgs.put("reason", "   ");
        dirtyArgs.put("exchangeProductId", "1001");
        dirtyArgs.put("authorization", "secret");
        dirtyArgs.put("bogus", null);

        StepLog okStep = executor.run(executor.newTurn(), "demo_query", dirtyArgs, ctx);
        assertTrue(okStep.success());
        assertEquals(Map.of("orderSn", "ORDER_1"), executedArgs.get());
        assertFalse(okStep.arguments().containsKey("reason"));
        assertFalse(okStep.arguments().containsKey("exchangeProductId"));

        // Blank required parameter is still preserved so validate() rejects it cleanly
        Map<String, Object> missingReq = new HashMap<>();
        missingReq.put("orderSn", "  ");
        StepLog invalidStep = executor.run(executor.newTurn(), "demo_query", missingReq, ctx);
        assertFalse(invalidStep.success());
        assertEquals("PARAM", invalidStep.errorKind());

        // Same-args dedup treats calls differing only in blank optional / undeclared keys as identical
        TurnGuard failGuard = executor.newTurn();
        Map<String, Object> failA = new HashMap<>();
        failA.put("orderSn", "FAIL_ORDER");
        failA.put("reason", "");
        StepLog firstFail = executor.run(failGuard, "demo_query", failA, ctx);
        assertEquals("REJECTED", firstFail.errorKind());

        Map<String, Object> failB = new HashMap<>();
        failB.put("orderSn", "FAIL_ORDER");
        failB.put("extraHallucinated", "abc");
        StepLog secondFail = executor.run(failGuard, "demo_query", failB, ctx);
        assertEquals("SAME_ARGS", secondFail.errorKind());
    }
}
