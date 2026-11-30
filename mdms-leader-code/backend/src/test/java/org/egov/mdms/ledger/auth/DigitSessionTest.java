package org.egov.mdms.ledger.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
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

class DigitSessionTest {

    private static final String LOGIN_RESPONSE = """
            {"access_token":"tok-1","token_type":"bearer","refresh_token":"r","expires_in":604799,"scope":"read",
             "UserRequest":{"uuid":"abe37ec0","userName":"BM1","name":"BM","type":"EMPLOYEE","tenantId":"demo",
                            "roles":[{"name":"Boundary Manager","code":"BOUNDARY_MANAGER","tenantId":"demo"}]}}""";

    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final DigitSession session = new DigitSession(builder, new ObjectMapper(),
            new LedgerProperties("https://unified-dev.digit.org", new LedgerProperties.Mdms("/mdms-v2", "demo", 10), "/audit-service"));

    @Test
    void loginAsEmployeeKeepsTheTokenAndTheUser() {
        server.expect(requestTo("https://unified-dev.digit.org/user/oauth/token"))
                .andExpect(header("Authorization", "Basic ZWdvdi11c2VyLWNsaWVudDo="))
                .andExpect(content().formDataContains(java.util.Map.of(
                        "username", "BM1", "password", "pw", "grant_type", "password", "tenantId", "demo", "userType", "EMPLOYEE")))
                .andRespond(withSuccess(LOGIN_RESPONSE, MediaType.APPLICATION_JSON));

        DigitSession.User user = session.login("BM1", "pw");

        assertThat(user.uuid()).isEqualTo("abe37ec0");
        assertThat(user.name()).isEqualTo("BM");
        assertThat(user.roles()).containsExactly("BOUNDARY_MANAGER");
        assertThat(session.accessToken()).isEqualTo("tok-1");
        server.verify();
    }

    @Test
    void aLateRefusalOfAnOldTokenKeepsTheNewLogin() {
        server.expect(requestTo("https://unified-dev.digit.org/user/oauth/token"))
                .andRespond(withSuccess(LOGIN_RESPONSE, MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://unified-dev.digit.org/user/oauth/token"))
                .andRespond(withSuccess(LOGIN_RESPONSE.replace("tok-1", "tok-2"), MediaType.APPLICATION_JSON));
        session.login("BM1", "pw");
        session.login("BM1", "pw");

        assertThatThrownBy(() -> { throw session.expired("tok-1"); }).isInstanceOf(DigitSession.NotLoggedIn.class);

        assertThat(session.accessToken()).isEqualTo("tok-2");
        assertThat(session.endReason()).isNull();
    }

    @Test
    void wrongPasswordIsALoginFailureAndNoSession() {
        server.expect(requestTo("https://unified-dev.digit.org/user/oauth/token"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).body("{\"error\":\"invalid_request\"}").contentType(MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> session.login("BM1", "wrong"))
                .isInstanceOf(DigitSession.LoginFailed.class)
                .hasMessageContaining("did not accept");
        assertThat(session.user()).isNull();
    }

    @Test
    void withoutLoginOrAfterExpiryThereIsNoToken() {
        assertThatThrownBy(session::accessToken).isInstanceOf(DigitSession.NotLoggedIn.class);

        server.expect(requestTo("https://unified-dev.digit.org/user/oauth/token"))
                .andRespond(withSuccess(LOGIN_RESPONSE, MediaType.APPLICATION_JSON));
        session.login("BM1", "pw");
        session.expired("tok-1");
        assertThat(session.user()).isNull();
        assertThat(session.endReason()).contains("expired");
        assertThatThrownBy(session::accessToken).isInstanceOf(DigitSession.NotLoggedIn.class);
        session.logout();
        assertThat(session.endReason()).isNull();
    }

    @Test
    void anOutageOfTheLoginCheckIsNotAnExpiredToken() {
        String outage = "{\"Errors\":[{\"message\":\"I/O error on POST request for \\\"http://egov-user.egov:8080/user/_details\\\": Connection refused\"}]}";
        String badToken = "{\"Errors\":[{\"message\":\"400 on POST request for \\\"http://egov-user.egov:8080/user/_details\\\"\"}]}";
        assertThat(DigitSession.isLoginCheckDown(outage)).isTrue();
        assertThat(DigitSession.isInvalidToken(outage)).isFalse();
        assertThat(DigitSession.isInvalidToken(badToken)).isTrue();
        assertThat(DigitSession.isInvalidToken("{\"Errors\":[{\"message\":\"You are not authorized to access this resource\"}]}")).isFalse();
    }
}
