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
        when(session.expired("secret")).thenReturn(new DigitSession.NotLoggedIn("expired"));

        server.expect(requestTo("https://qa.digit.org/mdms-v2/schema/v1/_search"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON).body(
                        "{\"Errors\":[{\"code\":\"CustomException\",\"message\":\"400 on POST request for \\\"http://egov-user.egov:8080/user/_details\\\"\"}]}"));

        assertThatThrownBy(() -> client.searchSchemas("pb")).isInstanceOf(DigitSession.NotLoggedIn.class);
        verify(session).expired("secret");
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
        org.mockito.Mockito.verify(session, org.mockito.Mockito.never()).expired(org.mockito.ArgumentMatchers.anyString());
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

    private MdmsClient forwardedClient(RestClient.Builder builder) {
        when(session.accessToken()).thenReturn("secret");
        when(session.user()).thenReturn(new DigitSession.User("u-1", "SUPERUSER", "Ritik", "dev", java.util.List.of("MDMS_ADMIN")));
        org.egov.mdms.ledger.kube.MdmsPortForward pf = mock(org.egov.mdms.ledger.kube.MdmsPortForward.class);
        when(pf.enabled()).thenReturn(true);
        when(pf.awaitPort()).thenReturn(4321);
        when(pf.describe()).thenReturn("egov/mdms-v2 via kubectl context unified-dev-read");
        return new MdmsClient(builder, new ObjectMapper(), props("https://unified-dev.digit.org"), session, pf);
    }

    private static com.fasterxml.jackson.databind.node.ObjectNode record() {
        com.fasterxml.jackson.databind.node.ObjectNode mdms = new ObjectMapper().createObjectNode()
                .put("tenantId", "dev").put("schemaCode", "HCM-ADMIN-CONSOLE.schemas").put("uniqueIdentifier", "x");
        mdms.putObject("data").put("code", "x");
        return mdms;
    }

    @Test
    void writesGoThroughThePortForwardAsTheLoggedInUser() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = forwardedClient(builder);

        server.expect(requestTo("https://unified-dev.digit.org/mdms-v2/schema/v1/_search"))
                .andRespond(withSuccess("{\"SchemaDefinitions\":[{\"id\":\"schema-row-1\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://127.0.0.1:4321/mdms-v2/schema/v1/_search"))
                .andRespond(withSuccess("{\"SchemaDefinitions\":[{\"id\":\"schema-row-1\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://127.0.0.1:4321/mdms-v2/v2/_update/HCM-ADMIN-CONSOLE.schemas"))
                .andExpect(jsonPath("$.RequestInfo.authToken").value("secret"))
                .andExpect(jsonPath("$.RequestInfo.userInfo.uuid").value("u-1"))
                .andExpect(jsonPath("$.RequestInfo.userInfo.userName").value("SUPERUSER"))
                .andExpect(jsonPath("$.RequestInfo.userInfo.roles[0].code").value("MDMS_ADMIN"))
                .andExpect(jsonPath("$.RequestInfo.userInfo.roles[0].tenantId").value("dev"))
                .andExpect(jsonPath("$.Mdms.uniqueIdentifier").value("x"))
                .andRespond(withSuccess("{\"mdms\":[{\"id\":\"row-9\"}]}", MediaType.APPLICATION_JSON));

        assertThat(client.update(record()).path("id").asText()).isEqualTo("row-9");
        server.verify();
    }

    @Test
    void aForwardToAnotherClusterIsNeverWrittenTo() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MdmsClient client = forwardedClient(builder);

        server.expect(requestTo("https://unified-dev.digit.org/mdms-v2/schema/v1/_search"))
                .andRespond(withSuccess("{\"SchemaDefinitions\":[{\"id\":\"schema-row-1\"}]}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://127.0.0.1:4321/mdms-v2/schema/v1/_search"))
                .andRespond(withSuccess("{\"SchemaDefinitions\":[{\"id\":\"other-cluster\"}]}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.update(record()))
                .isInstanceOf(MdmsException.class)
                .hasMessageContaining("not the MDMS behind https://unified-dev.digit.org")
                .hasMessageContaining("Nothing was written");
        server.verify();
    }

    @Test
    void aStoppedForwardIsAReadableErrorAndNothingIsSent() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        when(session.accessToken()).thenReturn("secret");
        when(session.user()).thenReturn(new DigitSession.User("u-1", "SUPERUSER", "Ritik", "dev", java.util.List.of()));
        org.egov.mdms.ledger.kube.MdmsPortForward pf = mock(org.egov.mdms.ledger.kube.MdmsPortForward.class);
        when(pf.enabled()).thenReturn(true);
        when(pf.describe()).thenReturn("egov/mdms-v2 via kubectl context unified-dev-read");
        when(pf.awaitPort()).thenThrow(new IllegalStateException("The kubectl port-forward to egov/mdms-v2 is not running: error: forbidden"));
        MdmsClient client = new MdmsClient(builder, new ObjectMapper(), props("https://unified-dev.digit.org"), session, pf);

        assertThatThrownBy(() -> client.update(record()))
                .isInstanceOf(MdmsException.class)
                .hasMessageContaining("port-forward")
                .hasMessageContaining("forbidden");
        server.verify();
    }
}
