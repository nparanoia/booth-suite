package com.booth.agent.ops;

import com.booth.agent.audit.ChatTranscriptRepository;
import com.booth.agent.audit.ConfirmAuditRepository;
import com.booth.agent.common.ApiException;
import com.booth.agent.common.Result;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.knowledge.KnowledgeService;
import com.booth.agent.llm.LlmProviderRegistry;
import com.booth.agent.write.WriteActionRecord;
import com.booth.agent.write.WriteActionRepository;
import com.booth.agent.write.WriteCircuitState;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Tag(name = "运营面板")
@RestController
@RequestMapping("/app/ops")
public class OpsController {

    private final OpsMetrics metrics;
    private final OpsAuthService opsAuthService;
    private final ChatTranscriptRepository transcripts;
    private final KnowledgeService knowledgeService;
    private final BoothAgentProperties properties;
    private final ObjectProvider<WriteActionRepository> writeActionRepository;
    private final ConfirmAuditRepository confirmAuditRepository;
    private final WriteCircuitState writeCircuitState;
    private final LlmProviderRegistry providerRegistry;

    public OpsController(OpsMetrics metrics, OpsAuthService opsAuthService,
                         ChatTranscriptRepository transcripts, KnowledgeService knowledgeService,
                         BoothAgentProperties properties, ObjectProvider<WriteActionRepository> writeActionRepository) {
        this(metrics, opsAuthService, transcripts, knowledgeService, properties, writeActionRepository,
                null, new WriteCircuitState(properties), null);
    }

    @Autowired
    public OpsController(OpsMetrics metrics, OpsAuthService opsAuthService,
                         ChatTranscriptRepository transcripts, KnowledgeService knowledgeService,
                         BoothAgentProperties properties, ObjectProvider<WriteActionRepository> writeActionRepository,
                         ObjectProvider<ConfirmAuditRepository> confirmAuditRepositoryProvider,
                         ObjectProvider<WriteCircuitState> writeCircuitStateProvider,
                         ObjectProvider<LlmProviderRegistry> providerRegistryProvider) {
        this(metrics, opsAuthService, transcripts, knowledgeService, properties, writeActionRepository,
                confirmAuditRepositoryProvider == null ? null : confirmAuditRepositoryProvider.getIfAvailable(),
                writeCircuitStateProvider == null ? new WriteCircuitState(properties)
                        : writeCircuitStateProvider.getIfAvailable(() -> new WriteCircuitState(properties)),
                providerRegistryProvider == null ? null : providerRegistryProvider.getIfAvailable());
    }

    public OpsController(OpsMetrics metrics, OpsAuthService opsAuthService,
                         ChatTranscriptRepository transcripts, KnowledgeService knowledgeService,
                         BoothAgentProperties properties, ObjectProvider<WriteActionRepository> writeActionRepository,
                         ConfirmAuditRepository confirmAuditRepository, WriteCircuitState writeCircuitState) {
        this(metrics, opsAuthService, transcripts, knowledgeService, properties, writeActionRepository,
                confirmAuditRepository, writeCircuitState, null);
    }

    public OpsController(OpsMetrics metrics, OpsAuthService opsAuthService,
                         ChatTranscriptRepository transcripts, KnowledgeService knowledgeService,
                         BoothAgentProperties properties, ObjectProvider<WriteActionRepository> writeActionRepository,
                         ConfirmAuditRepository confirmAuditRepository, WriteCircuitState writeCircuitState,
                         LlmProviderRegistry providerRegistry) {
        this.metrics = metrics;
        this.opsAuthService = opsAuthService;
        this.transcripts = transcripts;
        this.knowledgeService = knowledgeService;
        this.properties = properties;
        this.writeActionRepository = writeActionRepository;
        this.confirmAuditRepository = confirmAuditRepository;
        this.writeCircuitState = writeCircuitState != null ? writeCircuitState : new WriteCircuitState(properties);
        this.providerRegistry = providerRegistry;
    }

    @Operation(summary = "今日客服摘要", description = "需要管理员 Authorization: Bearer {adminToken}，会向商城网关校验身份。")
    @GetMapping("/summary")
    public Result<Map<String, Object>> summary(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        opsAuthService.requireAdmin(authorization);
        Map<String, Object> body = new LinkedHashMap<>(metrics.summary());
        body.put("writeCircuitOpen", writeCircuitState.isOpen());
        body.put("changeAddressEnabled", properties.agent().skills().changeAddressEnabled());
        body.put("humanTransferEnabled", properties.agent().skills().humanTransferEnabled());
        body.put("humanPhone", properties.agent().support().humanPhone());
        body.put("chatRetentionDays", properties.agent().support().chatRetentionDays());
        WriteActionRepository repo = writeActionRepository == null ? null : writeActionRepository.getIfAvailable();
        body.put("pendingReconcile", repo != null ? repo.countNeedReconcile() : 0);
        if (providerRegistry != null) {
            body.put("activeProvider", providerRegistry.activeProviderId());
            body.put("activeModel", providerRegistry.activeModel());
            body.put("availableProviders", providerRegistry.providerIds());
        }
        return Result.ok(body);
    }

    @Operation(summary = "查看当前模型渠道与可选列表")
    @GetMapping("/model")
    public Result<Map<String, Object>> modelCatalog(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        opsAuthService.requireAdmin(authorization);
        if (providerRegistry == null) {
            return Result.ok(Map.of(
                    "enabled", false,
                    "activeProvider", "",
                    "activeModel", "",
                    "fallbackEnabled", true,
                    "providers", List.of()
            ));
        }
        return Result.ok(providerRegistry.publicCatalog());
    }

    @Operation(summary = "运行时热切换全局默认模型渠道（无需重启）")
    @PostMapping("/model")
    public Result<Map<String, Object>> switchModel(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody ModelSwitchRequest body) {
        opsAuthService.requireAdmin(authorization);
        if (body == null || !StringUtils.hasText(body.provider())) {
            throw new ApiException(400, 40000, "provider 必填");
        }
        if (providerRegistry == null || !providerRegistry.hasProviders()) {
            throw new ApiException(400, 40000, "当前未配置任何可用大模型渠道");
        }
        return Result.ok(providerRegistry.switchActive(body.provider(), body.model()));
    }

    @Operation(summary = "切换写操作熔断开关")
    @PostMapping("/circuit")
    public Result<Map<String, Object>> toggleCircuit(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody CircuitToggleRequest body) {
        opsAuthService.requireAdmin(authorization);
        if (body == null || body.open() == null) {
            throw new ApiException(400, 40000, "open 必填（true/false）");
        }
        writeCircuitState.setOpen(body.open());
        return Result.ok(Map.of("writeCircuitOpen", writeCircuitState.isOpen()));
    }

    @Operation(summary = "对话取证查询")
    @GetMapping("/chats")
    public Result<List<Map<String, Object>>> chats(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(required = false) String memberHash,
            @RequestParam(required = false) String conversationId,
            @RequestParam(required = false) String orderSn,
            @RequestParam(defaultValue = "100") int limit) {
        opsAuthService.requireAdmin(authorization);
        return Result.ok(transcripts.search(memberHash, conversationId, orderSn, limit));
    }

    @Operation(summary = "知识块列表")
    @GetMapping("/knowledge")
    public Result<List<Map<String, Object>>> knowledge(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(defaultValue = "50") int limit) {
        opsAuthService.requireAdmin(authorization);
        return Result.ok(knowledgeService.list(limit));
    }

    @Operation(summary = "新增知识/活动说明（可带时效）")
    @PostMapping("/knowledge")
    public Result<Map<String, Object>> addKnowledge(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestBody KnowledgeUpsertRequest body) {
        opsAuthService.requireAdmin(authorization);
        if (body == null || !StringUtils.hasText(body.source()) || !StringUtils.hasText(body.heading())
                || !StringUtils.hasText(body.content())) {
            throw new ApiException(400, 40000, "source、heading、content 必填");
        }
        Instant from = parseInstant(body.validFrom());
        Instant to = parseInstant(body.validTo());
        knowledgeService.add(body.source().trim(), body.heading().trim(), body.content().trim(), from, to);
        return Result.ok(Map.of("ok", true));
    }

    @Operation(summary = "重新加载内置政策知识库")
    @PostMapping("/knowledge/reload")
    public Result<Map<String, Object>> reloadKnowledge(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        opsAuthService.requireAdmin(authorization);
        try {
            knowledgeService.reload();
        } catch (IOException exception) {
            throw new ApiException(500, 50001, "重载知识库失败: " + exception.getMessage());
        }
        return Result.ok(Map.of("ok", true));
    }

    @Operation(summary = "按 source 删除知识")
    @DeleteMapping("/knowledge")
    public Result<Map<String, Object>> deleteKnowledge(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam String source) {
        opsAuthService.requireAdmin(authorization);
        if (!StringUtils.hasText(source)) {
            throw new ApiException(400, 40000, "source 必填");
        }
        knowledgeService.removeSource(source.trim());
        return Result.ok(Map.of("ok", true));
    }

    @Operation(summary = "待核对写操作列表")
    @GetMapping("/reconcile")
    public Result<List<Map<String, Object>>> listReconcile(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestParam(defaultValue = "50") int limit) {
        opsAuthService.requireAdmin(authorization);
        WriteActionRepository repo = writeActionRepository == null ? null : writeActionRepository.getIfAvailable();
        if (repo == null) {
            return Result.ok(List.of());
        }
        List<Map<String, Object>> rows = repo.listNeedReconcile(limit).stream()
                .map(OpsController::toReconcileMap)
                .toList();
        return Result.ok(rows);
    }

    @Operation(summary = "人工核销待核对写操作")
    @PostMapping("/reconcile/{id}/resolve")
    public Result<Map<String, Object>> resolveReconcile(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable long id,
            @RequestBody ReconcileResolveRequest body) {
        OpsAuthService.AdminPrincipal admin = opsAuthService.requireAdmin(authorization);
        if (body == null || body.succeeded() == null) {
            throw new ApiException(400, 40000, "succeeded 必填（true/false）");
        }
        WriteActionRepository repo = writeActionRepository == null ? null : writeActionRepository.getIfAvailable();
        if (repo == null) {
            throw new ApiException(503, 50301, "写操作仓储未就绪");
        }
        WriteActionRecord before = repo.findById(id).orElse(null);
        String ref = StringUtils.hasText(body.resultRef()) ? body.resultRef().trim() : "ADMIN_RESOLVED";
        String resolvedBy = admin == null ? "admin" : admin.displayName();
        boolean updated = repo.resolveByAdmin(id, body.succeeded(), ref, body.note(), resolvedBy);
        if (!updated) {
            throw new ApiException(409, 40901, "该记录已处理或不存在");
        }
        if (before != null && confirmAuditRepository != null) {
            String note = StringUtils.hasText(body.note())
                    ? body.note().trim()
                    : (body.succeeded() ? "核实已完成" : "人工核销失败");
            confirmAuditRepository.upsert(
                    before.ticketId(),
                    before.memberHash(),
                    before.action(),
                    before.orderSn(),
                    before.orderItemId(),
                    before.conversationId(),
                    body.succeeded(),
                    body.succeeded() ? 0 : 50000,
                    body.succeeded() ? ref : null,
                    "管理员(" + resolvedBy + ")核销: " + note,
                    Instant.now()
            );
        }
        return Result.ok(Map.of("ok", true));
    }

    private static Map<String, Object> toReconcileMap(WriteActionRecord record) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", record.id());
        row.put("ticketId", record.ticketId());
        row.put("action", record.action());
        row.put("orderSn", record.orderSn());
        row.put("orderItemId", record.orderItemId());
        row.put("attempts", record.attempts());
        row.put("maxAttempts", record.maxAttempts());
        row.put("lastError", record.lastError());
        row.put("resolvedBy", record.resolvedBy());
        row.put("createdAt", record.createdAt());
        row.put("updatedAt", record.updatedAt());
        return row;
    }

    private static Instant parseInstant(String raw) {
        if (!StringUtils.hasText(raw)) {
            return null;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (DateTimeParseException exception) {
            throw new ApiException(400, 40000, "时间格式必须为 ISO-8601，例如 2026-05-01T00:00:00Z");
        }
    }

    public record CircuitToggleRequest(Boolean open) {
    }

    public record ModelSwitchRequest(String provider, String model) {
    }

    public record KnowledgeUpsertRequest(
            String source,
            String heading,
            String content,
            String validFrom,
            String validTo
    ) {
    }

    public record ReconcileResolveRequest(
            Boolean succeeded,
            String resultRef,
            String note
    ) {
    }
}
