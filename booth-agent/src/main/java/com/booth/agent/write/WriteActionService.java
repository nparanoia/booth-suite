package com.booth.agent.write;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.booth.agent.chat.ChatResponse;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Tokens;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.confirm.ConfirmTicket;
import com.booth.agent.confirm.ParamFingerprints;
import com.booth.agent.session.SessionService;
import com.booth.agent.store.StoreApi;
import com.booth.agent.tool.OrderJson;
import com.booth.agent.trace.TraceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 写操作唯一执行入口：只认确认卡 {@link #confirm}，绝不由对话直调。
 * 基于一次性 ticketId + 部分唯一索引保证幂等，超时/服务不可用标 NEED_RECONCILE 后由同票重试先查证再决定是否重放。
 */
@Slf4j
@Service
public class WriteActionService {

    private static final int MAX_ATTEMPTS = 3;
    private static final int CODE_RETURN_EXISTS = 30602;

    private final ConfirmService confirmService;
    private final WriteActionRepository repository;
    private final StoreApi storeApi;
    private final SessionService sessionService;
    private final TraceService traceService;
    private final WriteCircuitState circuitState;
    private final ObjectMapper objectMapper;

    public WriteActionService(ConfirmService confirmService,
                              WriteActionRepository repository,
                              StoreApi storeApi,
                              SessionService sessionService,
                              TraceService traceService,
                              BoothAgentProperties properties,
                              ObjectMapper objectMapper) {
        this(confirmService, repository, storeApi, sessionService, traceService,
                new WriteCircuitState(properties), objectMapper);
    }

    @Autowired
    public WriteActionService(ConfirmService confirmService,
                              WriteActionRepository repository,
                              StoreApi storeApi,
                              SessionService sessionService,
                              TraceService traceService,
                              WriteCircuitState circuitState,
                              ObjectMapper objectMapper) {
        this.confirmService = confirmService;
        this.repository = repository;
        this.storeApi = storeApi;
        this.sessionService = sessionService;
        this.traceService = traceService;
        this.circuitState = circuitState;
        this.objectMapper = objectMapper;
    }

    public ChatResponse confirm(String bearerToken, String ticketId) {
        return confirm(bearerToken, Tokens.bearer(bearerToken), ticketId);
    }

    public ChatResponse confirm(String bearerToken, String memberKey, String ticketId) {
        String token = Tokens.bearer(bearerToken);
        String resolvedKey = StringUtils.hasText(memberKey) ? memberKey : token;
        String memberHash = Tokens.identityHash(resolvedKey);
        long started = System.nanoTime();

        Optional<WriteActionRecord> existing = repository.findByTicketId(ticketId);
        if (existing.isPresent() && existing.get().status() == WriteActionStatus.SUCCESS) {
            return handleExistingRow(token, resolvedKey, memberHash, existing.get(), started);
        }
        if (circuitState.isOpen()) {
            throw new ApiException(503, 50301, "写操作暂时关闭（熔断），请稍后再试或致电店主");
        }
        if (existing.isPresent()) {
            return handleExistingRow(token, resolvedKey, memberHash, existing.get(), started);
        }

        ConfirmTicket ticket;
        try {
            ticket = confirmService.require(resolvedKey, ticketId);
        } catch (ApiException exception) {
            Optional<WriteActionRecord> raced = repository.findByTicketId(ticketId);
            if (raced.isPresent()) {
                return handleExistingRow(token, resolvedKey, memberHash, raced.get(), started);
            }
            log.info("confirm audit ticketId={} success=false code={} message={}",
                    ticketId, exception.getCode(), exception.getMessage());
            sessionService.recordAudit(resolvedKey, ticketId, null, false, exception.getCode(), null, exception.getMessage());
            traceService.recordConfirm(resolvedKey, conversationOf(ticketId), "ticketId=" + ticketId,
                    false, String.valueOf(exception.getCode()), started);
            throw exception;
        }

        String fingerprint = StringUtils.hasText(ticket.paramFingerprint())
                ? ticket.paramFingerprint()
                : ParamFingerprints.of(ticket.action(), ticket.orderSn(), ticket.orderItemId(),
                ticket.reason(), ticket.description());
        String payloadJson = writePayloadJson(new WritePayload(ticket.reason(), ticket.description()));

        WriteActionRecord row;
        try {
            row = repository.insertPending(ticket.ticketId(), ticket.memberTokenHash(), ticket.action(), fingerprint,
                    ticket.orderSn(), ticket.orderItemId(), ticket.conversationId(), payloadJson, MAX_ATTEMPTS);
        } catch (DuplicateKeyException duplicate) {
            Optional<WriteActionRecord> raced = repository.findByTicketId(ticket.ticketId());
            if (raced.isPresent()) {
                return handleExistingRow(token, resolvedKey, memberHash, raced.get(), started);
            }
            throw new ApiException(409, 40901, "该订单有同类型操作正在处理或待核对，请稍后再试");
        }

        confirmService.deleteAfterAccepted(ticket);
        WriteCommand command = WriteCommand.fromTicket(ticket, fingerprint);
        return executeWrite(token, resolvedKey, command, row, started);
    }

    public ChatResponse discard(String bearerToken, String ticketId) {
        return discard(bearerToken, Tokens.bearer(bearerToken), ticketId);
    }

    public ChatResponse discard(String bearerToken, String memberKey, String ticketId) {
        String token = Tokens.bearer(bearerToken);
        String resolvedKey = StringUtils.hasText(memberKey) ? memberKey : token;
        Optional<ConfirmTicket> discarded = confirmService.discard(resolvedKey, ticketId);
        discarded.ifPresent(ticket -> sessionService.clearPending(resolvedKey, ticket.conversationId()));
        Map<String, Object> debug = new LinkedHashMap<>();
        debug.put("discarded", discarded.isPresent());
        debug.put("ticketId", ticketId == null ? "" : ticketId);
        return new ChatResponse(
                "已取消本次操作，未提交到商城。",
                "CHITCHAT",
                discarded.map(ConfirmTicket::conversationId).orElse(null),
                null,
                List.of(),
                debug
        );
    }

    /** 待核对条数，供运营面板展示。 */
    public int pendingReconcileCount() {
        return repository.countNeedReconcile();
    }

    private ChatResponse handleExistingRow(String token, String memberKey, String memberHash,
                                           WriteActionRecord row, long started) {
        if (!row.memberHash().equals(memberHash)) {
            throw new ApiException(403, 40301, "确认单与当前登录不一致");
        }
        return switch (row.status()) {
            case SUCCESS -> replayResponse(row);
            case PENDING -> throw new ApiException(409, 40901, "该操作正在处理中，请稍候，勿重复提交");
            case FAILED -> {
                String err = StringUtils.hasText(row.lastError()) ? row.lastError() : "商城拒绝";
                throw new ApiException(400, 40004, "该确认单已处理失败：" + err + "，请重新发起");
            }
            case NEED_RECONCILE -> reconcileAndRetry(token, memberKey, row, started);
        };
    }

    private ChatResponse reconcileAndRetry(String token, String memberKey, WriteActionRecord row, long started) {
        if (!repository.claimForReconcile(row.id())) {
            throw new ApiException(409, 40901, "该操作正在核对中，请稍候");
        }
        WriteActionType type = WriteActionType.from(row.action());
        WritePayload payload = readPayload(row.payloadJson());
        WriteCommand command = new WriteCommand(
                row.ticketId(), row.memberHash(), type, row.orderSn(), row.orderItemId(),
                payload.reason(), payload.description(), row.conversationId(), row.paramFingerprint()
        );

        Optional<String> appliedRef;
        try {
            appliedRef = probeStoreApplied(token, command, payload);
        } catch (ToolExecutionException exception) {
            String err = exception.kind() == ToolErrorKind.TIMEOUT || exception.kind() == ToolErrorKind.UNAVAILABLE
                    ? "核对状态暂不可用，请稍后再试"
                    : exception.getMessage();
            repository.releaseBackToReconcile(row.id(), err);
            traceService.recordConfirm(memberKey, row.conversationId(), argumentSummary(type, row.orderSn()),
                    false, String.valueOf(exception.code()), started);
            if (exception.kind() == ToolErrorKind.TIMEOUT || exception.kind() == ToolErrorKind.UNAVAILABLE) {
                throw new ApiException(502, 50401, "核对商城状态超时或服务暂不可用，请稍后重试确认");
            }
            throw mapToApiException(exception);
        } catch (RuntimeException exception) {
            String err = safeError("核对状态异常", exception);
            repository.releaseBackToReconcile(row.id(), err);
            traceService.recordConfirm(memberKey, row.conversationId(), argumentSummary(type, row.orderSn()),
                    false, "50202", started);
            throw new ApiException(502, 50202, "核对商城状态异常，请稍后重试或联系客服处理");
        }
        if (appliedRef.isPresent()) {
            String resultRef = appliedRef.get();
            repository.markSuccess(row.id(), resultRef);
            log.info("write reconcile hit action={} member={} orderSn={} ticketId={} resultRef={}",
                    type, Tokens.identityHash(memberKey), row.orderSn(), row.ticketId(), resultRef);
            sessionService.recordAudit(memberKey, row.ticketId(), command.asTicket(), true, 0, resultRef,
                    auditMessage(type));
            sessionService.clearPending(memberKey, row.conversationId());
            traceService.recordConfirm(memberKey, row.conversationId(), argumentSummary(type, row.orderSn()),
                    true, null, started);
            return successResponse(type, row.orderSn(), row.orderItemId(), payload, resultRef, row.id(),
                    false, true, null);
        }

        if (row.attempts() >= row.maxAttempts()) {
            String msg = "超过最大重试次数，请刷新订单状态确认";
            repository.markFailed(row.id(), msg, false);
            sessionService.recordAudit(memberKey, row.ticketId(), command.asTicket(), false, 50402, null, msg);
            sessionService.clearPending(memberKey, row.conversationId());
            traceService.recordConfirm(memberKey, row.conversationId(), argumentSummary(type, row.orderSn()),
                    false, "50402", started);
            throw new ApiException(502, 50402, msg);
        }

        return executeWrite(token, memberKey, command, row, started);
    }

    private Optional<String> probeStoreApplied(String token, WriteCommand command, WritePayload payload) {
        return switch (command.type()) {
            case APPLY_RETURN -> findExistingReturnId(token, command.orderSn(), command.orderItemId());
            case CANCEL_ORDER -> {
                JsonNode order = storeApi.getOrder(token, command.orderSn());
                yield order != null && OrderJson.closed(order.get("status"))
                        ? Optional.of(command.orderSn())
                        : Optional.empty();
            }
            case CHANGE_ADDRESS -> {
                JsonNode order = storeApi.getOrder(token, command.orderSn());
                ReceiverAddress expected = parseReceiver(payload.description());
                yield expected.matchesOrder(order)
                        ? Optional.of(command.orderSn())
                        : Optional.empty();
            }
        };
    }

    private ChatResponse executeWrite(String token, String memberKey, WriteCommand command,
                                      WriteActionRecord row, long started) {
        WriteActionType type = command.type();
        String resultRef;
        String customReply = null;
        try {
            if (type == WriteActionType.APPLY_RETURN) {
                try {
                    JsonNode data = storeApi.applyReturn(token, command.orderSn(), Map.of(
                            "orderItemId", command.orderItemId(),
                            "reason", command.reason() == null ? "七天无理由" : command.reason(),
                            "description", command.description() == null ? "" : command.description()
                    ));
                    resultRef = returnIdOf(data);
                } catch (ToolExecutionException exception) {
                    if (isReturnAlreadyExists(exception)) {
                        String existingId = findExistingReturnId(token, command.orderSn(), command.orderItemId())
                                .orElse("已存在");
                        resultRef = existingId;
                        customReply = "该商品已提交过售后（单号 " + existingId + "），未重复建单。";
                    } else {
                        throw exception;
                    }
                }
            } else if (type == WriteActionType.CANCEL_ORDER) {
                storeApi.cancelOrder(token, command.orderSn());
                resultRef = command.orderSn();
            } else if (type == WriteActionType.CHANGE_ADDRESS) {
                ReceiverAddress address = parseReceiver(command.description());
                storeApi.updateReceiver(token, command.orderSn(), address.toStoreBody());
                resultRef = command.orderSn();
            } else {
                throw ToolExecutionException.ready(ToolErrorKind.PARAM, 40003, "不支持的写动作");
            }
        } catch (ToolExecutionException exception) {
            boolean needReconcile = isUncertain(exception);
            repository.markFailed(row.id(), exception.getMessage(), needReconcile);
            log.info("write audit action={} member={} orderSn={} ticketId={} success=false code={} needReconcile={} message={}",
                    type, Tokens.identityHash(memberKey), command.orderSn(), command.ticketId(),
                    exception.code(), needReconcile, exception.getMessage());
            sessionService.recordAudit(memberKey, command.ticketId(), command.asTicket(), false, exception.code(), null,
                    exception.getMessage());
            if (!needReconcile) {
                sessionService.clearPending(memberKey, command.conversationId());
            }
            traceService.recordConfirm(memberKey, command.conversationId(), argumentSummary(type, command.orderSn()),
                    false, String.valueOf(exception.code()), started);
            if (needReconcile) {
                throw new ApiException(502, exception.code(),
                        type.verb() + "响应超时或服务暂不可用，请稍后点击确认卡重试（系统会先核对商城状态，不会重复建单）");
            }
            throw mapToApiException(exception);
        } catch (RuntimeException exception) {
            String err = safeError("执行异常", exception);
            repository.markFailed(row.id(), err, true);
            log.warn("write unexpected failure action={} member={} orderSn={} ticketId={} message={}",
                    type, Tokens.identityHash(memberKey), command.orderSn(), command.ticketId(), err, exception);
            sessionService.recordAudit(memberKey, command.ticketId(), command.asTicket(), false, 50202, null, err);
            traceService.recordConfirm(memberKey, command.conversationId(), argumentSummary(type, command.orderSn()),
                    false, "50202", started);
            throw new ApiException(502, 50202, type.verb() + "处理异常，请稍后点击确认卡重试核对");
        }
        return completeSuccess(memberKey, command, row, resultRef, customReply, started);
    }

    private static boolean isUncertain(ToolExecutionException exception) {
        return exception.kind() == ToolErrorKind.TIMEOUT || exception.kind() == ToolErrorKind.UNAVAILABLE;
    }

    private static String safeError(String prefix, RuntimeException exception) {
        String msg = exception.getMessage();
        return StringUtils.hasText(msg) ? prefix + ": " + msg : prefix + ": " + exception.getClass().getSimpleName();
    }

    private ChatResponse completeSuccess(String memberKey, WriteCommand command, WriteActionRecord row,
                                         String resultRef, String customReply, long started) {
        WriteActionType type = command.type();
        repository.markSuccess(row.id(), resultRef);
        log.info("write audit action={} member={} orderSn={} ticketId={} success=true resultRef={}",
                type, Tokens.identityHash(memberKey), command.orderSn(), command.ticketId(), resultRef);
        sessionService.recordAudit(memberKey, command.ticketId(), command.asTicket(), true, 0, resultRef,
                auditMessage(type));
        sessionService.clearPending(memberKey, command.conversationId());
        traceService.recordConfirm(memberKey, command.conversationId(), argumentSummary(type, command.orderSn()),
                true, null, started);
        WritePayload payload = new WritePayload(command.reason(), command.description());
        return successResponse(type, command.orderSn(), command.orderItemId(), payload, resultRef, row.id(),
                customReply != null, false, customReply);
    }

    private ChatResponse replayResponse(WriteActionRecord row) {
        WriteActionType type = WriteActionType.from(row.action());
        WritePayload payload = readPayload(row.payloadJson());
        return successResponse(type, row.orderSn(), row.orderItemId(), payload, row.resultRef(), row.id(),
                true, false, null);
    }

    private ChatResponse successResponse(WriteActionType type, String orderSn, Long orderItemId,
                                         WritePayload payload, String resultRef, long writeLogId,
                                         boolean replay, boolean reconciled, String customReply) {
        Map<String, Object> debug = new LinkedHashMap<>();
        debug.put("orderSn", orderSn);
        debug.put("writeLogId", writeLogId);
        if (replay) {
            debug.put("idempotentReplay", true);
        }
        if (reconciled) {
            debug.put("reconciled", true);
        }
        String reply;
        if (type == WriteActionType.CANCEL_ORDER) {
            debug.put("cancelled", true);
            reply = customReply != null ? customReply : "订单 " + orderSn + " 已取消。";
            if (replay && customReply == null) {
                reply = reply + "（与此前确认相同，未重复办理）";
            }
        } else if (type == WriteActionType.CHANGE_ADDRESS) {
            debug.put("addressUpdated", true);
            if (customReply != null) {
                reply = customReply;
            } else {
                String summary = "";
                if (StringUtils.hasText(payload.description())) {
                    try {
                        summary = "：" + parseReceiver(payload.description()).displaySummary();
                    } catch (RuntimeException ignored) {
                        summary = "";
                    }
                }
                reply = "订单 " + orderSn + " 的收货地址已更新" + summary + "。";
                if (replay) {
                    reply = reply + "（与此前确认相同，未重复办理）";
                }
            }
        } else {
            String ref = resultRef == null ? "-" : resultRef;
            debug.put("returnId", ref);
            if (customReply != null) {
                reply = customReply;
            } else {
                reply = "【售后·完成】售后已提交：订单 " + orderSn
                        + (orderItemId == null ? "" : " 明细 " + orderItemId)
                        + "，售后单号 " + ref + "。可在「我的售后」中查看进度。";
                if (replay) {
                    reply = reply + "（与此前确认相同，未重复建单）";
                }
            }
        }
        return new ChatResponse(reply, type.intent().name(), null, null, List.of(), debug);
    }

    private Optional<String> findExistingReturnId(String token, String orderSn, Long orderItemId) {
        try {
            JsonNode returns = storeApi.listReturns(token);
            if (returns == null || !returns.isArray()) {
                return Optional.empty();
            }
            for (JsonNode item : returns) {
                String sn = OrderJson.text(item, "orderSn");
                if (!orderSn.equals(sn)) {
                    continue;
                }
                if (orderItemId != null) {
                    JsonNode itemIdNode = item.get("orderItemId");
                    if (itemIdNode != null && itemIdNode.canConvertToLong() && itemIdNode.asLong() != orderItemId) {
                        continue;
                    }
                }
                String id = returnIdOf(item);
                if (!"unknown".equals(id)) {
                    return Optional.of(id);
                }
                return Optional.of("已存在");
            }
            return Optional.empty();
        } catch (ToolExecutionException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            return Optional.empty();
        }
    }

    private static boolean isReturnAlreadyExists(ToolExecutionException exception) {
        if (exception.code() == CODE_RETURN_EXISTS) {
            return true;
        }
        String msg = exception.getMessage();
        return msg != null && msg.contains("已申请过售后");
    }

    private static ApiException mapToApiException(ToolExecutionException exception) {
        int http = switch (exception.kind()) {
            case AUTH -> 403;
            case PARAM -> 400;
            default -> 502;
        };
        return new ApiException(http, exception.code(), exception.getMessage());
    }

    private String conversationOf(String ticketId) {
        var audit = sessionService.findAudit(ticketId);
        if (audit == null || audit.conversationId() == null) {
            return ticketId;
        }
        return audit.conversationId();
    }

    private static String argumentSummary(WriteActionType type, String orderSn) {
        return switch (type) {
            case CANCEL_ORDER -> "orderSn=" + orderSn + ",action=cancel";
            case CHANGE_ADDRESS -> "orderSn=" + orderSn + ",action=change_address";
            case APPLY_RETURN -> "orderSn=" + orderSn;
        };
    }

    private static String auditMessage(WriteActionType type) {
        return switch (type) {
            case APPLY_RETURN -> "售后已提交";
            case CANCEL_ORDER -> "订单已取消";
            case CHANGE_ADDRESS -> "收货地址已修改";
        };
    }

    private ReceiverAddress parseReceiver(String json) {
        if (!StringUtils.hasText(json)) {
            throw ToolExecutionException.ready(ToolErrorKind.PARAM, 400, "地址信息不完整，请重新发起改地址");
        }
        try {
            ReceiverAddress address = objectMapper.readValue(json, ReceiverAddress.class);
            if (!StringUtils.hasText(address.receiverName())
                    || !StringUtils.hasText(address.receiverPhone())
                    || !StringUtils.hasText(address.receiverDetailAddress())) {
                throw ToolExecutionException.ready(ToolErrorKind.PARAM, 400, "地址信息不完整，请重新发起改地址");
            }
            return address;
        } catch (JsonProcessingException exception) {
            throw ToolExecutionException.ready(ToolErrorKind.PARAM, 400, "地址信息格式异常，请重新发起改地址");
        }
    }

    private String writePayloadJson(WritePayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private WritePayload readPayload(String json) {
        if (!StringUtils.hasText(json)) {
            return new WritePayload(null, null);
        }
        try {
            return objectMapper.readValue(json, WritePayload.class);
        } catch (JsonProcessingException exception) {
            return new WritePayload(null, null);
        }
    }

    private static String returnIdOf(JsonNode data) {
        if (data == null || data.isNull()) {
            return "unknown";
        }
        if (data.isNumber() || data.isTextual()) {
            return data.asText();
        }
        if (data.isObject() && data.path("id").canConvertToLong()) {
            return data.path("id").asText();
        }
        return "unknown";
    }

    private record WritePayload(String reason, String description) {
    }

    private record WriteCommand(
            String ticketId,
            String memberHash,
            WriteActionType type,
            String orderSn,
            Long orderItemId,
            String reason,
            String description,
            String conversationId,
            String fingerprint
    ) {
        static WriteCommand fromTicket(ConfirmTicket ticket, String fingerprint) {
            return new WriteCommand(ticket.ticketId(), ticket.memberTokenHash(),
                    WriteActionType.from(ticket.action()), ticket.orderSn(),
                    ticket.orderItemId(), ticket.reason(), ticket.description(),
                    ticket.conversationId(), fingerprint);
        }

        ConfirmTicket asTicket() {
            return new ConfirmTicket(ticketId, memberHash, type.name(), orderSn, orderItemId,
                    reason, description, null, conversationId, fingerprint);
        }
    }
}
