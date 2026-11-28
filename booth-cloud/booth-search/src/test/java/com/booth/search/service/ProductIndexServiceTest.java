package com.booth.search.service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.ElasticsearchException;
import co.elastic.clients.elasticsearch._types.ErrorCause;
import co.elastic.clients.elasticsearch._types.ErrorResponse;
import com.booth.api.product.dto.ProductSearchDocDTO;
import com.booth.search.support.SearchIndexNames;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Function;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ProductIndexServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void writeAllIgnores404And409OnAliasDelete() throws Exception {
        ElasticsearchClient es = mock(ElasticsearchClient.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);

        when(es.delete(any(Function.class)))
                .thenThrow(esException(404))
                .thenThrow(esException(409));

        ProductIndexService service = new ProductIndexService(es, redis);
        ProductSearchDocDTO doc1 = new ProductSearchDocDTO(
                1L, false, 1L, "n1", "sub", "kw", 1L, 2L, "B", "C", BigDecimal.TEN, 0, null, 1L, List.of());
        ProductSearchDocDTO doc2 = new ProductSearchDocDTO(
                2L, false, 2L, "n2", "sub", "kw", 1L, 2L, "B", "C", BigDecimal.TEN, 0, null, 2L, List.of());

        service.writeAll(SearchIndexNames.ALIAS, List.of(doc1, doc2));
        verify(es, times(2)).delete(any(Function.class));
    }

    private static ElasticsearchException esException(int status) {
        ErrorResponse error = ErrorResponse.of(b -> b.status(status).error(ErrorCause.of(c -> c.type("err").reason("err"))));
        return new ElasticsearchException("delete", error);
    }
}
