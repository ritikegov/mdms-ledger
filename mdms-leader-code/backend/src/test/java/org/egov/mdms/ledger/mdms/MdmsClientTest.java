package org.egov.mdms.ledger.mdms;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.egov.mdms.ledger.auth.DigitSession;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;

class MdmsClientTest {

    private final DigitSession session = mock(DigitSession.class);

    private static LedgerProperties props(String baseUrl) {
        return new LedgerProperties(baseUrl, new LedgerProperties.Mdms("/mdms-v2", "pb", 2), "/audit-service");
    }

    private MdmsClient client(RestClient.Builder builder, String baseUrl) {
        when(session.accessToken()).thenReturn("secret");
        return new MdmsClient(builder, new ObjectMapper(), props(baseUrl), session);
    }

    @Test
    void pagesThroughDataAndSendsTokenForDomain() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "https://qa.digit.org");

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
    void expiredTokenEndsTheSession() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "https://qa.digit.org");
        when(session.expired()).thenReturn(new DigitSession.NotLoggedIn("expired"));

        server.expect(requestTo("https://qa.digit.org/mdms-v2/schema/v1/_search"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON).body(
                        "{\"Errors\":[{\"code\":\"CustomException\",\"message\":\"400 on POST request for \\\"http://egov-user.egov:8080/user/_details\\\"\"}]}"));

        assertThatThrownBy(() -> client.searchSchemas("pb")).isInstanceOf(DigitSession.NotLoggedIn.class);
        verify(session).expired();
    }

    @Test
    void actionTheRoleLacksIsRefusedButKeepsTheSession() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "https://qa.digit.org");

        server.expect(requestTo("https://qa.digit.org/mdms-v2/v2/_count"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON).body(
                        "{\"Errors\":[{\"code\":\"CustomException\",\"message\":\"You are not authorized to access this resource\"}]}"));

        assertThatThrownBy(() -> client.count("pb", "HCM.Types"))
                .isInstanceOfSatisfying(MdmsException.class, e -> assertThat(e.notAllowed()).isTrue());
        org.mockito.Mockito.verify(session, org.mockito.Mockito.never()).expired();
    }

    @Test
    void surfacesMdmsErrorCodes() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "https://qa.digit.org");

        server.expect(requestTo("https://qa.digit.org/mdms-v2/v2/_search"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"Errors\":[{\"code\":\"INVALID_TENANT\",\"message\":\"bad tenant\"}]}"));

        assertThatThrownBy(() -> client.searchData("pb", null))
                .isInstanceOf(MdmsException.class)
                .hasMessageContaining("HTTP 400")
                .hasMessageContaining("INVALID_TENANT: bad tenant");
    }

    @Test
    void noOwnRowsWhenSearchFallsBackToAParentTenant() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "http://localhost:8094");

        server.expect(requestTo("http://localhost:8094/mdms-v2/v2/_search"))
                .andExpect(jsonPath("$.MdmsCriteria.limit").value(1))
                .andRespond(withSuccess("{\"mdms\":[{\"tenantId\":\"pb\"}]}", MediaType.APPLICATION_JSON));

        assertThat(client.hasOwnRows("pb.amritsar", "HCM.Types")).isFalse();
        server.verify();
    }

    @Test
    void countsTheTenantsOwnRecords() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "http://localhost:8094");

        server.expect(requestTo("http://localhost:8094/mdms-v2/v2/_search"))
                .andRespond(withSuccess("{\"mdms\":[{\"tenantId\":\"pb.amritsar\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://localhost:8094/mdms-v2/v2/_count"))
                .andExpect(jsonPath("$.MdmsCriteria.tenantId").value("pb.amritsar"))
                .andRespond(withSuccess("{\"totalCount\":7}", MediaType.APPLICATION_JSON));

        assertThat(client.hasOwnRows("pb.amritsar", "HCM.Types")).isTrue();
        assertThat(client.count("pb.amritsar", "HCM.Types")).isEqualTo(7);
        server.verify();
    }

    @Test
    void writesCarryTheTokenAndNoUserSoTheGatewaySetsIt() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = client(builder, "https://qa.digit.org");
        ObjectMapper json = new ObjectMapper();

        server.expect(requestTo("https://qa.digit.org/mdms-v2/v2/_update/HCM.Types"))
                .andExpect(jsonPath("$.RequestInfo.authToken").value("secret"))
                .andExpect(jsonPath("$.RequestInfo.userInfo").doesNotExist())
                .andRespond(withSuccess("{\"mdms\":[{\"id\":\"1\"}]}", MediaType.APPLICATION_JSON));

        client.update(json.createObjectNode().put("schemaCode", "HCM.Types"));
        server.verify();
    }
}
