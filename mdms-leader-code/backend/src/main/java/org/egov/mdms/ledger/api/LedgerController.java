package org.egov.mdms.ledger.api;

import java.util.LinkedHashMap;
import java.util.Map;

import org.egov.mdms.ledger.auth.DigitSession;
import org.egov.mdms.ledger.config.LedgerProperties;
import org.egov.mdms.ledger.kube.MdmsPortForward;
import org.egov.mdms.ledger.mdms.MdmsClient;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class LedgerController {

    private final LedgerProperties properties;
    private final MdmsClient mdmsClient;
    private final DigitSession session;
    private final MdmsPortForward portForward;

    public LedgerController(LedgerProperties properties, MdmsClient mdmsClient, DigitSession session, MdmsPortForward portForward) {
        this.properties = properties;
        this.mdmsClient = mdmsClient;
        this.session = session;
        this.portForward = portForward;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        Map<String, Object> mdms = new LinkedHashMap<>();
        mdms.put("url", properties.mdmsRootUrl());
        mdms.put("tenantId", properties.mdms().tenantId());
        DigitSession.User user = session.user();
        if (user != null) {
            try {
                mdmsClient.ping(properties.mdms().tenantId());
                mdms.put("reachable", true);
            } catch (DigitSession.NotLoggedIn e) {
                user = null;
            } catch (org.egov.mdms.ledger.mdms.MdmsException e) {
                mdms.put("reachable", false);
                mdms.put("error", e.explain());
            } catch (RuntimeException e) {
                mdms.put("reachable", false);
                mdms.put("error", e.getMessage());
            }
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clusterEnv", properties.clusterEnvName());
        body.put("mdms", mdms);
        // Where creates and updates go: "gateway", or the port-forward and its state.
        body.put("writes", portForward.enabled() ? portForward.snapshot() : Map.of("state", "GATEWAY"));
        body.put("user", user);
        if (user == null) {
            body.put("sessionEnded", session.endReason());
        }
        return body;
    }

    public record LoginRequest(String username, String password) {
    }

    @PostMapping("/login")
    public DigitSession.User login(@RequestBody LoginRequest req) {
        return session.login(req.username(), req.password());
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout() {
        session.logout();
        return ResponseEntity.noContent().build();
    }
}
