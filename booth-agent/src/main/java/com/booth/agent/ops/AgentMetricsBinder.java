package com.booth.agent.ops;

import com.booth.agent.write.WriteActionRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * 注册待人工核对写操作 Gauge，供 Prometheus 告警与 Grafana 展示。
 */
@Component
public class AgentMetricsBinder {

    private final ObjectProvider<MeterRegistry> meterRegistryProvider;
    private final ObjectProvider<WriteActionRepository> repositoryProvider;

    public AgentMetricsBinder(ObjectProvider<MeterRegistry> meterRegistryProvider,
                              ObjectProvider<WriteActionRepository> repositoryProvider) {
        this.meterRegistryProvider = meterRegistryProvider;
        this.repositoryProvider = repositoryProvider;
    }

    @PostConstruct
    public void bind() {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry == null) {
            return;
        }
        Gauge.builder("booth.agent.write.pending_reconcile", this, AgentMetricsBinder::pendingReconcileCount)
                .description("待人工核对或重放核查的 Agent 写操作数")
                .register(registry);
    }

    private double pendingReconcileCount() {
        WriteActionRepository repository = repositoryProvider.getIfAvailable();
        if (repository == null) {
            return 0.0;
        }
        try {
            return repository.countNeedReconcile();
        } catch (RuntimeException exception) {
            return 0.0;
        }
    }
}
