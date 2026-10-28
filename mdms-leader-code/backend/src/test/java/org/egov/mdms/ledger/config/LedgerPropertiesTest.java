package org.egov.mdms.ledger.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class LedgerPropertiesTest {

    private static LedgerProperties props(String env, String baseUrl, String contextPath, String token, boolean docker) {
        return new LedgerProperties(env,
                new LedgerProperties.Mdms(baseUrl, contextPath, token, "pb", docker, 500),
                new LedgerProperties.Git("git@github.com:me/mdms-ledger.git", "main", "/tmp/w", "mdms-leader-data", null, "/tmp/kh"));
    }

    @Test
    void domainUrlUsesTokenAndContextPath() {
        LedgerProperties p = props("qa", "https://unified-dev.digit.org/", "/mdms-v2/", "tok", false);
        assertThat(p.usesAccessToken()).isTrue();
        assertThat(p.mdmsRootUrl()).isEqualTo("https://unified-dev.digit.org/mdms-v2");
        assertThat(p.envDataDir()).isEqualTo("mdms-leader-data/qa");
    }

    @Test
    void contextPathDiffersPerCluster() {
        assertThat(props("dev", "https://x.digit.org", "mdms-v2-dev", "t", false).mdmsRootUrl())
                .isEqualTo("https://x.digit.org/mdms-v2-dev");
        assertThat(props("dev", "https://x.digit.org", "", "t", false).mdmsRootUrl())
                .isEqualTo("https://x.digit.org");
    }

    @Test
    void localhostIgnoresTokenAndIsRewrittenInsideDocker() {
        LedgerProperties p = props("dev", "http://localhost:8094", "/mdms-v2", null, true);
        assertThat(p.usesAccessToken()).isFalse();
        assertThat(p.mdmsRootUrl()).isEqualTo("http://host.docker.internal:8094/mdms-v2");
        assertThat(props("dev", "http://127.0.0.1:8094", "/mdms-v2", null, false).mdmsRootUrl())
                .isEqualTo("http://127.0.0.1:8094/mdms-v2");
    }

    @Test
    void domainWithoutTokenFailsFast() {
        assertThatThrownBy(() -> props("qa", "https://unified-qa.digit.org", "/mdms-v2", "", false))
                .hasMessageContaining("ACCESS_TOKEN is required");
    }

    @Test
    void rejectsBadEnvNameAndHttpsRepo() {
        assertThatThrownBy(() -> props("QA env", "http://localhost:1", "/m", null, false))
                .hasMessageContaining("CLUSTER_ENV_NAME");
        assertThatThrownBy(() -> new LedgerProperties("qa",
                new LedgerProperties.Mdms("http://localhost:1", "/m", null, "pb", false, 10),
                new LedgerProperties.Git("https://github.com/me/r.git", "main", "/w", "d", null, "/k")))
                .hasMessageContaining("SSH URL");
    }
}
