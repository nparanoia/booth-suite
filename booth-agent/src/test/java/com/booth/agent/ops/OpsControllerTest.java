package com.booth.agent.ops;

import com.booth.agent.audit.ChatTranscriptRepository;
import com.booth.agent.audit.ConfirmAuditRepository;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.knowledge.KnowledgeService;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.support.Props;
import com.booth.agent.write.WriteActionRecord;
import com.booth.agent.write.WriteActionRepository;
import com.booth.agent.write.WriteActionStatus;
import com.booth.agent.write.WriteCircuitState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = OpsController.class)
@Import(OpsControllerTest.TestBeans.class)
class OpsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private WriteCircuitState writeCircuitState;

    @MockitoBean
    private OpsMetrics metrics;

    @MockitoBean
    private OpsAuthService opsAuthService;

    @MockitoBean
    private ChatTranscriptRepository transcripts;

    @MockitoBean
    private KnowledgeService knowledgeService;

    @MockitoBean
    private WriteActionRepository writeActionRepository;

    @MockitoBean
    private ConfirmAuditRepository confirmAuditRepository;

    @BeforeEach
    void allowAdmin() {
        when(opsAuthService.requireAdmin("Bearer adm"))
                .thenReturn(new OpsAuthService.AdminPrincipal(7L, "ops-admin"));
    }

    @Test
    void resolveRequiresSucceededBoolean() throws Exception {
        mockMvc.perform(post("/app/ops/reconcile/1/resolve")
                        .header("Authorization", "Bearer adm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"resultRef\":\"9001\",\"note\":\"missing flag\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));
    }

    @Test
    void resolveRecordsAdminIdentityAndSyncsConfirmAudit() throws Exception {
        WriteActionRecord before = new WriteActionRecord(
                1L, "tk-1", "m:1001", "APPLY_RETURN", "fp", "202610301234567890", 1001L, "c1",
                "{}", WriteActionStatus.NEED_RECONCILE, 1, 3, "timeout", null,
                Instant.now(), Instant.now(), null);
        when(writeActionRepository.findById(1L)).thenReturn(Optional.of(before));
        when(writeActionRepository.resolveByAdmin(1L, true, "R-9001", "核实完成", "ops-admin")).thenReturn(true);

        mockMvc.perform(post("/app/ops/reconcile/1/resolve")
                        .header("Authorization", "Bearer adm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"succeeded\":true,\"resultRef\":\"R-9001\",\"note\":\"核实完成\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        verify(confirmAuditRepository).upsert(
                eq("tk-1"), eq("m:1001"), eq("APPLY_RETURN"), eq("202610301234567890"),
                eq(1001L), eq("c1"), eq(true), eq(0), eq("R-9001"),
                eq("管理员(ops-admin)核销: 核实完成"), any(Instant.class));
    }

    @Test
    void invalidTimestampInAddKnowledgeReturns400AndCircuitCanToggle() throws Exception {
        mockMvc.perform(post("/app/ops/knowledge")
                        .header("Authorization", "Bearer adm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"source\":\"promo.md\",\"heading\":\"活动\",\"content\":\"规则\",\"validFrom\":\"not-iso\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40000));

        mockMvc.perform(post("/app/ops/circuit")
                        .header("Authorization", "Bearer adm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"open\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.writeCircuitOpen").value(true));
        assertTrue(writeCircuitState.isOpen());
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        BoothAgentProperties boothAgentProperties() {
            return Props.rules();
        }

        @Bean
        WriteCircuitState writeCircuitState(BoothAgentProperties properties) {
            return new WriteCircuitState(properties, new InMemoryConfirmStore());
        }
    }
}
