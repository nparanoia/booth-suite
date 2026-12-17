package com.booth.agent.tool;

import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.session.ConversationMemory;
import com.booth.agent.session.SessionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** 转人工：生成交接单号并写入会话交接审计，同时返回店主电话与服务时段。 */
@Component
public class TransferHumanTool implements AgentTool {

    private final BoothAgentProperties properties;
    private final SessionService sessionService;

    public TransferHumanTool(BoothAgentProperties properties) {
        this(properties, (SessionService) null);
    }

    public TransferHumanTool(BoothAgentProperties properties, SessionService sessionService) {
        this.properties = properties;
        this.sessionService = sessionService;
    }

    @Autowired
    public TransferHumanTool(BoothAgentProperties properties, ObjectProvider<SessionService> sessionServiceProvider) {
        this(properties, sessionServiceProvider == null ? null : sessionServiceProvider.getIfAvailable());
    }

    @Override
    public String name() {
        return ToolNames.TRANSFER_HUMAN;
    }

    @Override
    public String description() {
        return "用户要求人工客服或遇投诉升级时，生成带对话上下文的交接单号，并告知店主电话与服务时段。";
    }

    @Override
    public Map<String, Object> jsonSchema() {
        return Schemas.object(Map.of(), List.of());
    }

    @Override
    public List<String> signatureKeys() {
        return List.of();
    }

    @Override
    public String validate(Map<String, Object> args) {
        return null;
    }

    @Override
    public ToolResult execute(ToolContext context, Map<String, Object> args) {
        if (!properties.agent().skills().humanTransferEnabled()) {
            return new ToolResult("当前未开通电话转人工，请继续在对话中说明问题。", null, List.of());
        }
        String handoffRef = "HO-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase(Locale.ROOT);
        ConversationMemory memory = sessionService != null && context != null
                && StringUtils.hasText(context.memberKey()) && StringUtils.hasText(context.conversationId())
                ? sessionService.load(context.memberKey(), context.conversationId())
                : null;
        String orderSn = memory == null ? null : memory.orderSn();
        String issue = context != null && StringUtils.hasText(context.message())
                ? clipIssue(context.message())
                : "会员申请人工介入";
        if (sessionService != null && context != null && StringUtils.hasText(context.memberKey())) {
            ConfirmTicket handoffAudit = new ConfirmTicket(
                    handoffRef, null, "TRANSFER_HUMAN", orderSn, null,
                    issue, "转人工交接", Instant.now(), context.conversationId(), null);
            sessionService.recordAudit(context.memberKey(), handoffRef, handoffAudit,
                    true, 0, handoffRef, "已生成人工交接记录");
        }
        var support = properties.agent().support();
        StringBuilder reply = new StringBuilder();
        reply.append("已为您生成人工交接单号：").append(handoffRef);
        if (StringUtils.hasText(orderSn)) {
            reply.append("（关联订单 ").append(orderSn).append("）");
        }
        reply.append("。\n店主电话：").append(support.humanPhone())
                .append("。\n接听说明：").append(support.humanHours())
                .append("。\n致电时可报交接单号 ").append(handoffRef)
                .append("，店主后台可直接查看本次对话与诉求摘要；本店没有在线座席排队。");
        return new ToolResult(reply.toString(), null, List.of());
    }

    private static String clipIssue(String text) {
        String cleaned = text.replaceAll("1\\d{10}", "***").replace('\n', ' ').trim();
        return cleaned.length() <= 64 ? cleaned : cleaned.substring(0, 64);
    }
}
