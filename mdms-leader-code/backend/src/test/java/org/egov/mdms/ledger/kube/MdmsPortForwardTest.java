package org.egov.mdms.ledger.kube;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.egov.mdms.ledger.config.LedgerProperties;
import org.junit.jupiter.api.Test;

class MdmsPortForwardTest {

    private static final LedgerProperties.Kube KUBE = new LedgerProperties.Kube("unified-dev", "egov");

    private static MdmsPortForward forward(String script, boolean healthy) {
        return new MdmsPortForward(KUBE, List.of("sh", "-c", script), port -> healthy, Duration.ofMillis(200));
    }

    @Test
    void readsThePortKubectlPicked() {
        assertThat(MdmsPortForward.portOf("Forwarding from 127.0.0.1:42133 -> 8080")).isEqualTo(42133);
        assertThat(MdmsPortForward.portOf("Forwarding from [::1]:42133 -> 8080")).isNull();
        assertThat(MdmsPortForward.portOf("Handling connection for 42133")).isNull();
    }

    @Test
    void aWorkingForwardIsUpOnItsPort() {
        MdmsPortForward pf = forward("echo 'Forwarding from 127.0.0.1:42133 -> 8080'; sleep 30", true);
        pf.start();
        try {
            assertThat(pf.awaitPort(Duration.ofSeconds(5))).isEqualTo(42133);
            assertThat(pf.snapshot().state()).isEqualTo(MdmsPortForward.State.UP);
            assertThat(pf.snapshot().error()).isNull();
        } finally {
            pf.stop();
        }
    }

    @Test
    void kubectlFailingIsReportedWithItsMessage() {
        MdmsPortForward pf = forward("echo 'error: context \"nope\" does not exist'; exit 1", true);
        pf.start();
        try {
            assertThatThrownBy(() -> pf.awaitPort(Duration.ofSeconds(1)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("egov/mdms-v2 via kubectl context unified-dev")
                    .hasMessageContaining("does not exist");
            assertThat(pf.snapshot().state()).isIn(MdmsPortForward.State.DOWN, MdmsPortForward.State.STARTING);
        } finally {
            pf.stop();
        }
    }

    @Test
    void aForwardWhoseServiceStopsAnsweringIsNotUsed() {
        MdmsPortForward pf = forward("echo 'Forwarding from 127.0.0.1:42133 -> 8080'; sleep 30", false);
        pf.start();
        try {
            assertThatThrownBy(() -> pf.awaitPort(Duration.ofSeconds(1))).isInstanceOf(IllegalStateException.class);
        } finally {
            pf.stop();
        }
    }

    @Test
    void withoutAKubeContextThereIsNoForward() {
        MdmsPortForward pf = new MdmsPortForward(LedgerProperties.Kube.OFF, List.of(), port -> true, Duration.ofMillis(200));
        pf.start();
        assertThat(pf.enabled()).isFalse();
        assertThat(pf.isRunning()).isFalse();
        assertThat(pf.snapshot().state()).isEqualTo(MdmsPortForward.State.OFF);
    }
}
