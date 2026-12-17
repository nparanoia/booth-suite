package com.booth.agent.store;

import com.fasterxml.jackson.databind.JsonNode;
import com.booth.agent.common.ToolErrorKind;
import com.booth.agent.common.ToolExecutionException;
import com.booth.agent.config.BoothAgentProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.Optional;

/**
 * 经 booth-cloud 网关调用前台接口。透传会员 Bearer，由网关鉴权。
 * 写操作统一经 WriteActionService（确认卡 + 幂等日志）调用；工具层勿绕过直调。
 */
@Component
public class StoreClient implements StoreApi {

    private static final String ORDER_SN = "^[0-9]{8,32}$";

    private final RestClient restClient;

    public StoreClient(RestClient.Builder restClientBuilder, BoothAgentProperties properties) {
        this.restClient = restClientBuilder
                .baseUrl(properties.gatewayBaseUrl())
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .build();
    }

    @Override
    public JsonNode getOrder(String token, String orderSn) {
        requireOrderSn(orderSn);
        return StoreErrors.unwrap(exchange(token, client -> client.get().uri("/trade/app/orders/" + orderSn)));
    }

    @Override
    public JsonNode listReturns(String token) {
        return StoreErrors.unwrap(exchange(token, client -> client.get().uri("/trade/app/returns")));
    }

    @Override
    public JsonNode applyReturn(String token, String orderSn, Map<String, Object> body) {
        requireOrderSn(orderSn);
        return StoreErrors.unwrap(exchange(token, client -> client.post()
                .uri("/trade/app/orders/" + orderSn + "/returns")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)));
    }

    @Override
    public JsonNode cancelOrder(String token, String orderSn) {
        requireOrderSn(orderSn);
        return StoreErrors.unwrap(exchange(token, client -> client.post()
                .uri("/trade/app/orders/" + orderSn + "/cancel")));
    }

    @Override
    public JsonNode updateReceiver(String token, String orderSn, Map<String, Object> body) {
        requireOrderSn(orderSn);
        return StoreErrors.unwrap(exchange(token, client -> client.put()
                .uri("/trade/app/orders/" + orderSn + "/receiver")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)));
    }

    @Override
    public JsonNode listOrders(String token, String status, int pageSize) {
        int clamped = Math.max(1, Math.min(10, pageSize));
        String normalizedStatus = status == null || status.isBlank() ? null : status.trim();
        return StoreErrors.unwrap(exchange(token, client -> client.get()
                .uri(uriBuilder -> uriBuilder.path("/trade/app/orders")
                        .queryParam("pageNum", 1)
                        .queryParam("pageSize", clamped)
                        .queryParamIfPresent("status", Optional.ofNullable(normalizedStatus))
                        .build())));
    }

    @Override
    public JsonNode searchProducts(String keyword, int pageSize) {
        int clamped = Math.max(1, Math.min(8, pageSize));
        String normalizedKeyword = keyword == null || keyword.isBlank() ? null : keyword.trim();
        return StoreErrors.unwrap(exchangePublic(client -> client.get()
                .uri(uriBuilder -> uriBuilder.path("/product/open/products")
                        .queryParam("pageNum", 1)
                        .queryParam("pageSize", clamped)
                        .queryParamIfPresent("keyword", Optional.ofNullable(normalizedKeyword))
                        .build())));
    }

    @Override
    public JsonNode getProductDetail(long productId) {
        if (productId <= 0) {
            throw ToolExecutionException.ready(ToolErrorKind.PARAM, 400, "商品 id 必须是正整数");
        }
        return StoreErrors.unwrap(exchangePublic(client -> client.get()
                .uri("/product/open/products/" + productId)));
    }

    private JsonNode exchange(String token, RequestCaller caller) {
        try {
            return caller.call(restClient)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException exception) {
            throw StoreErrors.response(exception);
        } catch (ResourceAccessException exception) {
            throw StoreErrors.access(exception);
        } catch (RestClientException exception) {
            throw ToolExecutionException.booth(ToolErrorKind.UNAVAILABLE, 502, "商城返回无法识别");
        }
    }

    private JsonNode exchangePublic(RequestCaller caller) {
        try {
            return caller.call(restClient)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException exception) {
            throw StoreErrors.response(exception);
        } catch (ResourceAccessException exception) {
            throw StoreErrors.access(exception);
        } catch (RestClientException exception) {
            throw ToolExecutionException.booth(ToolErrorKind.UNAVAILABLE, 502, "商城返回无法识别");
        }
    }

    private static void requireOrderSn(String orderSn) {
        if (orderSn == null || !orderSn.matches(ORDER_SN)) {
            throw ToolExecutionException.ready(ToolErrorKind.PARAM, 400, "订单号格式不正确");
        }
    }

    @FunctionalInterface
    private interface RequestCaller {
        RestClient.RequestHeadersSpec<?> call(RestClient client);
    }
}
