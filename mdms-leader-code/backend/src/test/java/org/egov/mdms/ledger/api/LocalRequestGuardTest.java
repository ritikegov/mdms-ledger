package org.egov.mdms.ledger.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class LocalRequestGuardTest {

    private final LocalRequestGuard guard = new LocalRequestGuard();

    private MockHttpServletResponse send(String method, String host, boolean header) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/publish");
        request.addHeader("Host", host);
        if (header) {
            request.addHeader(LocalRequestGuard.HEADER, "1");
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void theToolsOwnPageIsAllowed() throws Exception {
        assertThat(send("POST", "localhost:8085", true).getStatus()).isEqualTo(200);
        assertThat(send("GET", "127.0.0.1:8085", false).getStatus()).isEqualTo(200);
        assertThat(send("POST", "[::1]:8085", true).getStatus()).isEqualTo(200);
    }

    @Test
    void aForeignHostIsRefusedEvenWithTheHeader() throws Exception {
        assertThat(send("POST", "attacker.example:8085", true).getStatus()).isEqualTo(403);
        assertThat(send("GET", "attacker.example:8085", false).getStatus()).isEqualTo(403);
    }

    private MockHttpServletResponse sendTo(String method, String uri, String host, boolean header) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.addHeader("Host", host);
        if (header) {
            request.addHeader(LocalRequestGuard.HEADER, "1");
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        guard.doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    void pathTricksDoNotSkipTheChecks() throws Exception {
        for (String uri : new String[] {"/api;x/status", "/api;/publish", "/%61pi/status", "/API/status", "/"}) {
            assertThat(sendTo("GET", uri, "evil.example", true).getStatus()).as(uri).isEqualTo(403);
        }
        assertThat(sendTo("POST", "/api;/logout", "localhost:8085", false).getStatus()).isEqualTo(403);
        assertThat(sendTo("POST", "/%61pi/publish", "localhost:8085", false).getStatus()).isEqualTo(403);
    }

    @Test
    void everyMethodThatChangesSomethingNeedsTheHeader() throws Exception {
        for (String method : new String[] {"PUT", "PATCH", "DELETE"}) {
            assertThat(sendTo(method, "/api/publish", "localhost:8085", false).getStatus()).as(method).isEqualTo(403);
        }
        assertThat(sendTo("GET", "/", "localhost:8085", false).getStatus()).isEqualTo(200);
        assertThat(sendTo("HEAD", "/index.html", "127.0.0.1:8085", false).getStatus()).isEqualTo(200);
    }

    @Test
    void aPostWithoutTheHeaderIsRefused() throws Exception {
        MockHttpServletResponse response = send("POST", "localhost:8085", false);
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentAsString()).contains("FORBIDDEN_REQUEST");
    }
}
