package com.booth.agent.session;

import com.booth.agent.chat.ChatResponse;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.confirm.ConfirmService;
import com.booth.agent.support.InMemoryConfirmStore;
import com.booth.agent.support.Props;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class SessionServiceConcurrencyTest {

    @Test
    void concurrentRememberPreservesAllTurnsOnSameConversation() throws Exception {
        BoothAgentProperties props = Props.rules();
        ObjectMapper mapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build();
        InMemoryConfirmStore store = new InMemoryConfirmStore();
        ConfirmService confirm = new ConfirmService(store, mapper, props);
        SessionService sessionService = new SessionService(store, mapper, confirm);

        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                final int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    ChatResponse resp = new ChatResponse("回复" + idx, "CHITCHAT", "conv-conc",
                            null, List.of(), Map.of());
                    sessionService.remember("m:1001", "conv-conc", "提问" + idx, resp);
                    return null;
                }));
            }
            ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            for (Future<?> f : futures) {
                f.get(5, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        ConversationMemory memory = sessionService.load("m:1001", "conv-conc");
        assertNotNull(memory);
        assertEquals(threads * 2, memory.turns().size());
    }
}
