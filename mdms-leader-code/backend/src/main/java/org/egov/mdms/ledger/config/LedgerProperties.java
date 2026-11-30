package org.egov.mdms.ledger.config;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Local configuration, bound from the developer's .env file.
 * Validated eagerly so that a bad .env fails at startup with a readable message.
 */
@ConfigurationProperties(prefix = "ledger")
public record LedgerProperties(String baseUrl, Mdms mdms, String auditContextPath, Kube kube) {

    public record Mdms(String contextPath, String tenantId, int pageSize) {
    }

    /**
     * Where MDMS writes go. With a kube context set, the tool port-forwards to the mdms-v2
     * service in that namespace and sends creates and updates there; everything else still
     * goes through the gateway. Without one, writes go through the gateway too.
     */
    public record Kube(String context, String namespace) {

        private static final Pattern DNS_LABEL = Pattern.compile("[a-z0-9]([-a-z0-9]*[a-z0-9])?");

        public static final Kube OFF = new Kube(null, null);

        public Kube {
            if (!isBlank(context)) {
                if (isBlank(namespace) || !DNS_LABEL.matcher(namespace.trim()).matches()) {
                    throw new IllegalStateException("MDMS_NAMESPACE must be a Kubernetes namespace name like egov; got: " + namespace);
                }
                context = context.trim();
                namespace = namespace.trim();
            }
        }

        public boolean enabled() {
            return !isBlank(context);
        }
    }

    @ConstructorBinding
    public LedgerProperties {
        require(baseUrl, "BASE_URL");
        parseBaseUrl(baseUrl);
        require(mdms.tenantId(), "MDMS_TENANT_ID");
        kube = kube == null ? Kube.OFF : kube;
    }

    /** Writes through the gateway (no port-forward). */
    public LedgerProperties(String baseUrl, Mdms mdms, String auditContextPath) {
        this(baseUrl, mdms, auditContextPath, Kube.OFF);
    }

    /** The service's own path, e.g. /egov-mdms-service: the gateway routes by it, so the pod serves the same path. */
    public String mdmsContextPath() {
        return trimSlashes(mdms.contextPath());
    }

    /** The cluster's name for display, from the domain: https://unified-dev.digit.org gives unified-dev. */
    public String clusterEnvName() {
        String host = parseBaseUrl(baseUrl).getHost().toLowerCase(Locale.ROOT);
        int dot = host.indexOf('.');
        return dot > 0 && !Character.isDigit(host.charAt(0)) ? host.substring(0, dot) : host;
    }

    /** The cluster's gateway, e.g. https://unified-dev.digit.org. */
    public String gatewayUrl() {
        URI uri = parseBaseUrl(baseUrl);
        StringBuilder root = new StringBuilder(uri.getScheme()).append("://").append(uri.getHost());
        if (uri.getPort() != -1) {
            root.append(':').append(uri.getPort());
        }
        return root.append(trimSlashes(uri.getPath())).toString();
    }

    /** e.g. https://unified-dev.digit.org/mdms-v2 */
    public String mdmsRootUrl() {
        return gatewayUrl() + mdmsContextPath();
    }

    /** e.g. https://unified-dev.digit.org/audit-service */
    public String auditRootUrl() {
        return gatewayUrl() + trimSlashes(auditContextPath);
    }

    private static URI parseBaseUrl(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("BASE_URL is not a valid URL: " + baseUrl);
        }
        if (uri.getScheme() == null || uri.getHost() == null
                || !Set.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
            throw new IllegalStateException("BASE_URL must be the cluster's domain, like https://unified-dev.digit.org; got: " + baseUrl);
        }
        return uri;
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
