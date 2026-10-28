package org.egov.mdms.ledger.mdms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;

class MdmsClientTest {

    private static LedgerProperties props(String baseUrl, String token) {
        return new LedgerProperties("qa",
                new LedgerProperties.Mdms(baseUrl, "/mdms-v2", token, "pb", false, 2),
                new LedgerProperties.Git("git@github.com:me/r.git", "main", "/tmp/w", "mdms-leader-data", null, "/tmp/kh"));
    }

    @Test
    void pagesThroughDataAndSendsTokenForDomain() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = new MdmsClient(builder, new ObjectMapper(), props("https://qa.digit.org", "secret"));

        server.expect(requestTo("https://qa.digit.org/mdms-v2/v2/_search"))
                .andExpect(jsonPath("$.RequestInfo.authToken").value("secret"))
                .andExpect(jsonPath("$.MdmsCriteria.offset").value(0))
                .andRespond(withSuccess("{\"mdms\":[{\"id\":\"1\"},{\"id\":\"2\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://qa.digit.org/mdms-v2/v2/_search"))
                .andExpect(jsonPath("$.MdmsCriteria.offset").value(2))
                .andRespond(withSuccess("{\"mdms\":[{\"id\":\"3\"}]}", MediaType.APPLICATION_JSON));

        assertThat(client.searchData("pb", null)).extracting(n -> n.path("id").asText()).containsExactly("1", "2", "3");
        server.verify();
    }

    @Test
    void localhostDoesNotSendToken() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = new MdmsClient(builder, new ObjectMapper(), props("http://localhost:8094", "ignored"));

        server.expect(requestTo("http://localhost:8094/mdms-v2/schema/v1/_search"))
                .andExpect(jsonPath("$.RequestInfo.authToken").doesNotExist())
                .andRespond(withSuccess("{\"SchemaDefinitions\":[{\"code\":\"a.b\"}]}", MediaType.APPLICATION_JSON));

        assertThat(client.searchSchemas("pb")).hasSize(1);
        server.verify();
    }

    @Test
    void surfacesMdmsErrorCodes() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = new MdmsClient(builder, new ObjectMapper(), props("https://qa.digit.org", "t"));

        server.expect(requestTo("https://qa.digit.org/mdms-v2/v2/_search"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"Errors\":[{\"code\":\"INVALID_TENANT\",\"message\":\"bad tenant\"}]}"));

        assertThatThrownBy(() -> client.searchData("pb", null))
                .isInstanceOf(MdmsException.class)
                .hasMessageContaining("HTTP 400")
                .hasMessageContaining("INVALID_TENANT: bad tenant");
    }
}
