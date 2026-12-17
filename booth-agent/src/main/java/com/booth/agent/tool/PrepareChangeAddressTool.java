package com.booth.agent.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.store.StoreApi;
import com.booth.agent.write.ReceiverAddress;
import com.booth.agent.write.WriteActionType;
import com.booth.agent.write.WriteCircuitState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 校验通过后生成改地址确认卡；真正改址须由用户点击确认卡触发。 */
@Component
public class PrepareChangeAddressTool implements AgentTool {

    private final StoreApi storeApi;
    private final ConfirmService confirmService;
    private final BoothAgentProperties properties;
    private final ObjectMapper objectMapper;
    private final WriteCircuitState circuitState;

    public PrepareChangeAddressTool(StoreApi storeApi,
                                    ConfirmService confirmService,
                                    BoothAgentProperties properties,
                                    ObjectMapper objectMapper) {
        this(storeApi, confirmService, properties, objectMapper, new WriteCircuitState(properties));
    }

    @Autowired
    public PrepareChangeAddressTool(StoreApi storeApi,
                                    ConfirmService confirmService,
                                    BoothAgentProperties properties,
                                    ObjectMapper objectMapper,
                                    WriteCircuitState circuitState) {
        this.storeApi = storeApi;
        this.confirmService = confirmService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.circuitState = circuitState;
    }

    @Override
    public String name() {
        return ToolNames.PREPARE_CHANGE_ADDRESS;
    }

    @Override
    public String description() {
        return "核对待发货订单的改地址参数并生成确认卡（不会直接提交到商城，需用户在确认卡点确认）。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("orderSn", Schemas.string("订单号"));
        props.put("receiverName", Schemas.string("收货人"));
        props.put("receiverPhone", Schemas.string("手机号"));
        props.put("receiverProvince", Schemas.string("省"));
        props.put("receiverCity", Schemas.string("市"));
        props.put("receiverRegion", Schemas.string("区/县"));
        props.put("receiverDetailAddress", Schemas.string("详细地址"));
        return Schemas.object(props, List.of("orderSn", "receiverName", "receiverPhone", "receiverDetailAddress"));
    }

    @Override
    public List<String> signatureKeys() {
        return List.of("orderSn", "receiverDetailAddress", "receiverName", "receiverPhone");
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
        String orderSnError = Args.requireOrderSn(args);
        if (orderSnError != null) {
            return orderSnError;
        }
        if (!StringUtils.hasText(Args.text(args, "receiverName"))) {
            return "请提供收货人姓名";
        }
        if (!StringUtils.hasText(Args.text(args, "receiverPhone"))) {
            return "请提供收货人手机号";
        }
        if (!StringUtils.hasText(Args.text(args, "receiverDetailAddress"))) {
            return "请提供详细地址";
        }
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        if (!properties.agent().skills().changeAddressEnabled()) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 40010, "改地址技能未开启");
        }
        if (circuitState.isOpen()) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 50301,
                    "写操作暂时关闭（熔断），请稍后再试或致电店主");
        }
        String orderSn = Args.text(args, "orderSn");
        JsonNode data = storeApi.getOrder(context.memberToken(), orderSn);
        if (data == null || !data.isObject()) {
            throw ToolExecutionException.booth(ToolErrorKind.REJECTED, 40401, "未查到订单");
        }
        if (!OrderJson.waitDeliver(data.get("status"))) {
            throw ToolExecutionException.ready(ToolErrorKind.REJECTED, 30206,
                    "只有待发货订单可以改地址，当前状态：" + OrderJson.statusLabel(data.get("status")) + "。");
        }
        ReceiverAddress address = new ReceiverAddress(
                Args.text(args, "receiverName"),
                Args.text(args, "receiverPhone"),
                blank(Args.text(args, "receiverProvince"), "未知省"),
                blank(Args.text(args, "receiverCity"), "未知市"),
                blank(Args.text(args, "receiverRegion"), "未知区"),
                Args.text(args, "receiverDetailAddress")
        );
        String payloadJson = serializeAddress(address);
        ConfirmTicket ticket = confirmService.create(
                context.memberKey(),
                WriteActionType.CHANGE_ADDRESS.name(),
                orderSn,
                null,
                null,
                payloadJson,
                context.conversationId()
        );
        String summary = "订单 " + orderSn + " 收货地址改为：" + address.displaySummary();
        ChatResponse.ConfirmCard card = new ChatResponse.ConfirmCard(
                ticket.ticketId(), WriteActionType.CHANGE_ADDRESS.name(), orderSn, null, null, summary);
        return new ToolResult(
                "【改地址·待确认】" + summary + "。\n请核对无误后点击下方确认卡中的「确认提交」按钮。",
                card,
                List.of()
        );
    }

    private String serializeAddress(ReceiverAddress address) {
        try {
            return objectMapper.writeValueAsString(address);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String blank(String value, String fallback) {
        return StringUtils.hasText(value) ? value.trim() : fallback;
    }
}
