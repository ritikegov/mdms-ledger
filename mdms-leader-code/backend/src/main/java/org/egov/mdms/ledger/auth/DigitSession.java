package org.egov.mdms.ledger.auth;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The DIGIT login of whoever uses the tool. The access token is kept in memory only; the
 * gateway checks it on every call and records its user on every change.
 */
@Component
public class DigitSession {

    // DIGIT's public OAuth client (egov-user-client with an empty secret).
    private static final String CLIENT_AUTH = "Basic ZWdvdi11c2VyLWNsaWVudDo=";

    public record User(String uuid, String userName, String name, String tenantId, List<String> roles) {
    }

    private record Login(String accessToken, User user, Instant expiresAt) {
    }

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final LedgerProperties properties;
    private static final String EXPIRED = "Your DIGIT session has expired. Log in again.";

    private volatile Login login;
    // Why the last session ended without the user logging out; shown on the login screen.
    private volatile String endReason;

    public DigitSession(RestClient.Builder builder, ObjectMapper objectMapper, LedgerProperties properties) {
        this.restClient = builder.baseUrl(properties.gatewayUrl()).build();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public User login(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            throw new LoginFailed("Enter your DIGIT username and password.");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("username", username.trim());
        form.add("password", password);
        form.add("grant_type", "password");
        form.add("scope", "read");
        form.add("tenantId", properties.mdms().tenantId());
        form.add("userType", "EMPLOYEE");
        JsonNode response;
        try {
            String body = restClient.post()
                    .uri("/user/oauth/token")
                    .header(HttpHeaders.AUTHORIZATION, CLIENT_AUTH)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(String.class);
            response = objectMapper.readTree(body == null ? "{}" : body);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            throw new LoginFailed(status == 400 || status == 401
                    ? "DIGIT did not accept this username and password for tenant " + properties.mdms().tenantId() + "."
                    : "DIGIT login failed (HTTP " + status + ").");
        } catch (Exception e) {
            throw new LoginFailed("Could not reach DIGIT at " + properties.gatewayUrl() + ": " + e.getMessage());
        }
        String token = response.path("access_token").asText("");
        if (token.isEmpty()) {
            throw new LoginFailed("DIGIT login returned no access token.");
        }
        JsonNode u = response.path("UserRequest");
        List<String> roles = new ArrayList<>();
        u.path("roles").forEach(role -> roles.add(role.path("code").asText()));
        User user = new User(u.path("uuid").asText(null), u.path("userName").asText(null), u.path("name").asText(null),
                u.path("tenantId").asText(null), List.copyOf(roles));
        long expiresIn = response.path("expires_in").asLong(0);
        synchronized (this) {
            login = new Login(token, user, expiresIn > 0 ? Instant.now().plusSeconds(expiresIn) : null);
            endReason = null;
        }
        return user;
    }

    public void logout() {
        login = null;
        endReason = null;
    }

    /** Why the session ended (expired), or null if the user logged out or never logged in. */
    public String endReason() {
        return login == null || valid() == null ? endReason : null;
    }

    /** The logged-in user, or null. */
    public User user() {
        Login current = valid();
        return current == null ? null : current.user();
    }

    public String accessToken() {
        Login current = valid();
        if (current == null) {
            throw new NotLoggedIn("Log in with your DIGIT username and password.");
        }
        return current.accessToken();
    }

    /**
     * The gateway answers 401 both for a bad token and for an action the user's role lacks. Only
     * the first means the session is over: then its own token check (egov-user /user/_details)
     * is what failed.
     */
    public static boolean isInvalidToken(String responseBody) {
        return responseBody != null && !isLoginCheckDown(responseBody)
                && (responseBody.contains("user/_details") || responseBody.contains("InvalidAccessToken"));
    }

    /** The gateway could not reach egov-user to check the token: an outage, not an expired session. */
    public static boolean isLoginCheckDown(String responseBody) {
        return responseBody != null && responseBody.contains("user/_details")
                && (responseBody.contains("I/O error") || responseBody.contains("Connection refused")
                || responseBody.contains("timed out") || responseBody.contains("503"));
    }

    /**
     * The gateway rejected this token (expired or revoked): the user has to log in again. The
     * session ends only if the token is still the current one; a late refusal of an older token
     * must not end a login made since.
     */
    public synchronized NotLoggedIn expired(String rejectedToken) {
        Login current = login;
        if (current != null && current.accessToken().equals(rejectedToken)) {
            login = null;
            endReason = EXPIRED;
        }
        return new NotLoggedIn(EXPIRED);
    }

    private Login valid() {
        Login current = login;
        if (current != null && current.expiresAt() != null && Instant.now().isAfter(current.expiresAt())) {
            login = null;
            endReason = EXPIRED;
            return null;
        }
        return current;
    }

    public static class NotLoggedIn extends RuntimeException {
        public NotLoggedIn(String message) {
            super(message);
        }
    }

    public static class LoginFailed extends RuntimeException {
        public LoginFailed(String message) {
            super(message);
        }
    }
}
