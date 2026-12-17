package com.booth.agent.security;

import com.booth.agent.common.ApiException;
import com.booth.agent.config.BoothAgentProperties;
import com.booth.agent.support.Props;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MemberAuthServiceTest {

    @Test
    void verifiesMemberAgainstGatewayAndCachesPrincipal() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://gateway.test/user/app/members/me"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer tok-123"))
                .andRespond(withSuccess(
                        "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":42,\"username\":\"alice\"}}",
                        MediaType.APPLICATION_JSON));

        MemberAuthService service = new MemberAuthService(builder, props());
        MemberPrincipal first = service.requireMember("Bearer tok-123");
        MemberPrincipal second = service.requireMember("Bearer tok-123");

        assertEquals(42L, first.memberId());
        assertEquals("m:42", first.memberKey());
        assertEquals("alice", first.username());
        assertEquals("m:42", second.memberKey());
        server.verify();
    }

    @Test
    void rejectsMissingOrInvalidGatewayResponsesWith401() {
        MemberAuthService offline = new MemberAuthService(RestClient.builder(), props());
        ApiException missing = assertThrows(ApiException.class, () -> offline.requireMember(null));
        assertEquals(401, missing.getHttpStatus());
        assertEquals(40100, missing.getCode());

        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://gateway.test/user/app/members/me"))
                .andRespond(withSuccess("{\"code\":40100,\"message\":\"未登录\",\"data\":null}",
                        MediaType.APPLICATION_JSON));

        MemberAuthService service = new MemberAuthService(builder, props());
        ApiException invalid = assertThrows(ApiException.class, () -> service.requireMember("Bearer bad"));
        assertEquals(401, invalid.getHttpStatus());
        server.verify();
    }

    @Test
    void gatewayUnreachableThrows503() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://gateway.test/user/app/members/me"))
                .andRespond(request -> {
                    throw new RuntimeException("connection refused");
                });

        MemberAuthService service = new MemberAuthService(builder, props());
        ApiException ex = assertThrows(ApiException.class, () -> service.requireMember("Bearer tok-1"));
        assertEquals(503, ex.getHttpStatus());
        server.verify();
    }

    @Test
    void http401FromGatewayThrows401() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://gateway.test/user/app/members/me"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        MemberAuthService service = new MemberAuthService(builder, props());
        ApiException ex = assertThrows(ApiException.class, () -> service.requireMember("Bearer expired"));
        assertEquals(401, ex.getHttpStatus());
        server.verify();
    }

    private static BoothAgentProperties props() {
        return new BoothAgentProperties("http://gateway.test", Props.rules().agent());
    }
}
