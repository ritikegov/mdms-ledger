package org.egov.mdms.ledger.config;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Local configuration, bound from the developer's .env file.
 * Validated eagerly so that a bad .env fails at startup with a readable message.
 */
@ConfigurationProperties(prefix = "ledger")
public record LedgerProperties(String clusterEnvName, Mdms mdms, Git git) {

    private static final Pattern ENV_NAME = Pattern.compile("^[a-z0-9][a-z0-9-]{0,39}$");
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]", "host.docker.internal");
    private static final String DOCKER_HOST_ALIAS = "host.docker.internal";

    public record Mdms(String baseUrl, String contextPath, String accessToken, String tenantId,
                       boolean runningInDocker, int pageSize) {
    }

    public record Git(String repo, String branch, String workDir, String dataRoot,
                      String hostKnownHosts, String localKnownHosts) {
    }

    public LedgerProperties {
        require(clusterEnvName, "CLUSTER_ENV_NAME");
        if (!ENV_NAME.matcher(clusterEnvName).matches()) {
            throw new IllegalStateException("CLUSTER_ENV_NAME must be lowercase letters, digits or '-' (e.g. dev, qa, uat, demo); got: " + clusterEnvName);
        }
        require(mdms.baseUrl(), "BASE_URL_MDMS_V2");
        require(mdms.tenantId(), "MDMS_TENANT_ID");
        require(git.repo(), "GITHUB_REPO");
        require(git.branch(), "GITHUB_BRANCH");
        if (!(git.repo().startsWith("git@") || git.repo().startsWith("ssh://") || git.repo().startsWith("file:") || git.repo().startsWith("/"))) {
            throw new IllegalStateException("GITHUB_REPO must be an SSH URL (git@github.com:<owner>/<repo>.git) so your existing SSH access is used; got: " + git.repo());
        }
        URI uri = parseBaseUrl(mdms.baseUrl());
        if (!isLocal(uri) && isBlank(mdms.accessToken())) {
            throw new IllegalStateException("ACCESS_TOKEN is required when BASE_URL_MDMS_V2 points to a domain (" + uri.getHost() + ")");
        }
    }

    /** True when MDMS is reached through a local port-forward; the access token is then not sent. */
    public boolean usesAccessToken() {
        return !isLocal(parseBaseUrl(mdms.baseUrl()));
    }

    /**
     * Root URL for MDMS calls, e.g. https://unified-dev.digit.org/mdms-v2.
     * Inside Docker, "localhost" is the container itself, so it is rewritten to the host alias.
     */
    public String mdmsRootUrl() {
        URI uri = parseBaseUrl(mdms.baseUrl());
        String host = uri.getHost();
        if (mdms.runningInDocker() && isLoopback(host)) {
            host = DOCKER_HOST_ALIAS;
        }
        StringBuilder root = new StringBuilder(uri.getScheme()).append("://").append(host);
        if (uri.getPort() != -1) {
            root.append(':').append(uri.getPort());
        }
        root.append(trimSlashes(uri.getPath()));
        String contextPath = trimSlashes(mdms.contextPath());
        return root.append(contextPath).toString();
    }

    public String envDataDir() {
        return git.dataRoot() + "/" + clusterEnvName;
    }

    private static URI parseBaseUrl(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("BASE_URL_MDMS_V2 is not a valid URL: " + baseUrl);
        }
        if (uri.getScheme() == null || uri.getHost() == null
                || !Set.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("BASE_URL_MDMS_V2 must look like https://<domain> or http://localhost:<port>; got: " + baseUrl);
        }
        return uri;
    }

    private static boolean isLocal(URI uri) {
        return LOCAL_HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
    }

    private static boolean isLoopback(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("localhost") || h.equals("127.0.0.1") || h.equals("[::1]");
    }

    /** Normalises "/mdms-v2/" or "mdms-v2" to "/mdms-v2", and "" or "/" to "". */
    private static String trimSlashes(String path) {
        if (isBlank(path)) {
            return "";
        }
        String p = path.trim().replaceAll("^/+", "").replaceAll("/+$", "");
        return p.isEmpty() ? "" : "/" + p;
    }

    private static void require(String value, String envVar) {
        if (isBlank(value)) {
            throw new IllegalStateException(envVar + " is not set in .env");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
