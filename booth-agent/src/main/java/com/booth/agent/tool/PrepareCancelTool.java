package com.booth.agent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.store.StoreApi;
import com.booth.agent.write.WriteActionType;
import com.booth.agent.write.WriteCircuitState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** 校验通过后生成取消订单确认卡；真正取消须由用户点击确认卡触发。 */
@Component
public class PrepareCancelTool implements AgentTool {

    private final StoreApi storeApi;
    private final ConfirmService confirmService;
    private final WriteCircuitState circuitState;

    public PrepareCancelTool(StoreApi storeApi, ConfirmService confirmService, BoothAgentProperties properties) {
        this(storeApi, confirmService, new WriteCircuitState(properties));
    }

    @Autowired
    public PrepareCancelTool(StoreApi storeApi, ConfirmService confirmService, WriteCircuitState circuitState) {
        this.storeApi = storeApi;
        this.confirmService = confirmService;
        this.circuitState = circuitState;
    }

    @Override
    public String name() {
        return ToolNames.PREPARE_CANCEL;
    }

    @Override
    public String description() {
        return "核对待付款订单是否可取消并生成确认卡（不会直接提交到商城，需用户在确认卡点确认）。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of("orderSn", Schemas.string("订单号")), List.of("orderSn"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("orderSn");
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public boolean requiresConfirm() {
        return true;
    }

    @Override
    public String validate(Map<String, Object> args) {
        return Args.requireOrderSn(args);
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        if (circuitState.isOpen()) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 50301,
                    "写操作暂时关闭（熔断），请稍后再试或致电店主");
        }
        String orderSn = Args.text(args, "orderSn");
        JsonNode data = storeApi.getOrder(context.memberToken(), orderSn);
        if (data == null || !data.isObject()) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40401, "未查到订单");
        }
        if (!OrderJson.waitPay(data.get("status"))) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 30601,
                    "只有待付款订单可以取消，当前状态：" + OrderJson.statusLabel(data.get("status")) + "。");
        }
        ConfirmTicket ticket = confirmService.create(
                context.memberKey(),
                WriteActionType.CANCEL_ORDER.name(),
                orderSn,
                null,
                null,
                null,
                context.conversationId()
        );
        String summary = "取消待付款订单 " + orderSn;
        ChatResponse.ConfirmCard card = new ChatResponse.ConfirmCard(
                ticket.ticketId(), WriteActionType.CANCEL_ORDER.name(), orderSn, null, null, summary);
        return new ToolResult(
                "【取消订单·待确认】" + summary + "。\n请核对无误后点击下方确认卡中的「确认提交」按钮。",
                card,
                List.of()
        );
    }
}
