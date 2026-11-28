package com.booth.search.service;

import com.booth.api.product.ProductSearchClient;
import com.booth.api.product.dto.ProductSearchExportDTO;
import com.booth.common.core.exception.BizException;
import com.booth.search.error.SearchErrorCode;
import com.booth.search.support.SearchIndexNames;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

/**
 * 先记下正在重建的新索引，再按游标导入。这段时间里的增量会同时写旧索引和新索引。
 * 别名切换是一次请求，搜索在切换前后都读得到 product 别名。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IndexRebuildService {

    private static final int PAGE = 200;
    private static final Duration LOCK_TTL = Duration.ofMinutes(10);
    private static final Duration INDEX_TTL = Duration.ofMinutes(15);
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) else return 0 end",
            Long.class);

    private final StringRedisTemplate redis;
    private final ProductIndexService indexService;
    private final ProductSearchClient productSearchClient;

    public void rebuild() {
        String lockToken = UUID.randomUUID().toString();
        Boolean locked = redis.opsForValue().setIfAbsent(SearchIndexNames.REBUILD_LOCK, lockToken, LOCK_TTL);
        if (!Boolean.TRUE.equals(locked)) {
            throw new BizException(SearchErrorCode.REBUILD_BUSY);
        }
        String created = null;
        try {
            created = indexService.createIndex();
            redis.opsForValue().set(SearchIndexNames.REBUILD_INDEX, created, INDEX_TTL);
            importAll(created);
            indexService.switchAlias(created);
            log.info("商品索引已切换到 {}", created);
            created = null;
        } catch (RuntimeException e) {
            if (created != null) {
                indexService.deleteIndexQuietly(created);
            }
            throw e;
        } finally {
            redis.delete(SearchIndexNames.REBUILD_INDEX);
            unlock(lockToken);
        }
    }

    private void importAll(String index) {
        long afterId = 0;
        while (true) {
            ProductSearchExportDTO page = productSearchClient.export(afterId, PAGE).dataOrThrow();
            if (page.docs() != null && !page.docs().isEmpty()) {
                indexService.writeAll(index, page.docs());
            }
            redis.expire(SearchIndexNames.REBUILD_LOCK, LOCK_TTL);
            redis.expire(SearchIndexNames.REBUILD_INDEX, INDEX_TTL);
            if (!page.hasMore()) {
                return;
            }
            afterId = page.nextAfterId();
        }
    }

    private void unlock(String lockToken) {
        try {
            redis.execute(UNLOCK_SCRIPT, List.of(SearchIndexNames.REBUILD_LOCK), lockToken);
        } catch (RuntimeException e) {
            log.warn("释放索引重建锁失败", e);
        }
    }
}
