package org.egov.mdms.ledger.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LedgerPropertiesTest {

    private static LedgerProperties props(String baseUrl, String contextPath) {
        return new LedgerProperties(baseUrl, new LedgerProperties.Mdms(contextPath, "pb", 500), "/audit-service");
    }

    @Test
    void servicesAreReachedThroughTheGateway() {
        LedgerProperties p = props("https://unified-dev.digit.org/", "/mdms-v2/");
        assertThat(p.gatewayUrl()).isEqualTo("https://unified-dev.digit.org");
        assertThat(p.mdmsRootUrl()).isEqualTo("https://unified-dev.digit.org/mdms-v2");
        assertThat(p.auditRootUrl()).isEqualTo("https://unified-dev.digit.org/audit-service");
    }

    @Test
    void clusterNameComesFromTheDomain() {
        assertThat(props("https://unified-dev.digit.org", "/m").clusterEnvName()).isEqualTo("unified-dev");
        assertThat(props("https://UNIFIED-QA.digit.org/", "/m").clusterEnvName()).isEqualTo("unified-qa");
        assertThat(props("http://localhost:18200", "/m").clusterEnvName()).isEqualTo("localhost");
        assertThat(props("http://10.0.0.5:8080", "/m").clusterEnvName()).isEqualTo("10.0.0.5");
    }

    @Test
    void contextPathDiffersPerCluster() {
        assertThat(props("https://x.digit.org", "mdms-v2-dev").mdmsRootUrl()).isEqualTo("https://x.digit.org/mdms-v2-dev");
        assertThat(props("https://x.digit.org", "").mdmsRootUrl()).isEqualTo("https://x.digit.org");
    }

    @Test
    void badConfigFailsFast() {
        assertThatThrownBy(() -> props("", "/m")).hasMessageContaining("BASE_URL is not set");
        assertThatThrownBy(() -> props("unified-dev.digit.org", "/m")).hasMessageContaining("BASE_URL must be");
        assertThatThrownBy(() -> new LedgerProperties("https://x.digit.org", new LedgerProperties.Mdms("/m", "", 1), "/a"))
                .hasMessageContaining("MDMS_TENANT_ID");
    }
}
