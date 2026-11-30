package org.egov.mdms.ledger.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.egov.mdms.ledger.auth.DigitSession;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;

class AuditClientTest {

    private static String page(int from, int to) {
        return IntStream.range(from, to).mapToObj(i -> "{\"id\":\"log-" + i + "\"}")
                .collect(Collectors.joining(",", "{\"AuditLogs\":[", "]}"));
    }

    @Test
    void pagesThroughTheLogsOfOneRowAndDropsRepeats() {
        LedgerProperties props = new LedgerProperties("https://unified-dev.digit.org",
                new LedgerProperties.Mdms("/mdms-v2", "dev", 10), "/audit-service");
        DigitSession session = mock(DigitSession.class);
        when(session.accessToken()).thenReturn("tok");
        MdmsClient mdms = mock(MdmsClient.class);
        when(mdms.objectMapper()).thenReturn(new ObjectMapper());
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AuditClient client = new AuditClient(builder, mdms, props, session, 50);

        String base = "https://unified-dev.digit.org/audit-service/log/v1/_search?tenantId=dev&objectId=row-1&module=MDMS";
        server.expect(requestTo(base + "&offset=0&limit=30"))
                .andExpect(jsonPath("$.RequestInfo.authToken").value("tok"))
                .andRespond(withSuccess(page(0, 30), MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "&offset=30&limit=30"))
                .andRespond(withSuccess(page(29, 35), MediaType.APPLICATION_JSON));

        assertThat(client.logsOf("dev", "row-1")).hasSize(35);
        server.verify();
    }

    @Test
    void rowsWithoutAnIdAreAllKept() {
        LedgerProperties props = new LedgerProperties("https://unified-dev.digit.org",
                new LedgerProperties.Mdms("/mdms-v2", "dev", 10), "/audit-service");
        DigitSession session = mock(DigitSession.class);
        when(session.accessToken()).thenReturn("tok");
        MdmsClient mdms = mock(MdmsClient.class);
        when(mdms.objectMapper()).thenReturn(new ObjectMapper());
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        AuditClient client = new AuditClient(builder, mdms, props, session, 50);

        server.expect(requestTo("https://unified-dev.digit.org/audit-service/log/v1/_search?tenantId=dev&objectId=row-1&module=MDMS&offset=0&limit=30"))
                .andRespond(withSuccess("{\"AuditLogs\":[{\"operationType\":\"UPDATE\"},{\"operationType\":\"UPDATE\"},{\"id\":\"\"}]}",
                        MediaType.APPLICATION_JSON));

        assertThat(client.logsOf("dev", "row-1")).hasSize(3);
        server.verify();
    }
}
