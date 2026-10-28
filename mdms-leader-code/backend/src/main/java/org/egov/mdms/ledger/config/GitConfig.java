package org.egov.mdms.ledger.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.egov.mdms.ledger.git.GitCli;
import org.egov.mdms.ledger.git.LedgerRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GitConfig {

    @Bean
    public GitCli gitCli(LedgerProperties properties) throws IOException {
        return new GitCli(sshCommand(properties.git()));
    }

    @Bean
    public LedgerRepository ledgerRepository(LedgerProperties properties, GitCli gitCli) {
        return new LedgerRepository(properties, gitCli);
    }

    /**
     * Host keys are checked against the developer's own known_hosts (mounted read-only) so a
     * spoofed github.com is rejected; a host seen for the first time is remembered locally.
     */
    static String sshCommand(LedgerProperties.Git git) throws IOException {
        Path localKnownHosts = Path.of(git.localKnownHosts()).toAbsolutePath();
        Files.createDirectories(localKnownHosts.getParent());
        StringBuilder cmd = new StringBuilder("ssh -o BatchMode=yes -o ConnectTimeout=15")
                .append(" -o StrictHostKeyChecking=accept-new")
                .append(" -o UserKnownHostsFile=").append(localKnownHosts);
        if (git.hostKnownHosts() != null && !git.hostKnownHosts().isBlank() && Files.isReadable(Path.of(git.hostKnownHosts()))) {
            cmd.append(" -o GlobalKnownHostsFile=").append(git.hostKnownHosts());
        }
        return cmd.toString();
    }
}
