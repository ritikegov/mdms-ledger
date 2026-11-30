package org.egov.mdms.ledger.api;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The tool holds the user's DIGIT session, so only the tool's own page may use the API:
 * the Host must be this machine (blocks DNS rebinding), and every POST must carry X-Ledger,
 * which a page on another site cannot add without a preflight that is refused.
 *
 * Both checks apply to every path. Deciding by path would let "/api;x/..." or "/%61pi/..." slip
 * past the filter while Spring still routes them to the API.
 */
@Component
@Order(1)
public class LocalRequestGuard extends OncePerRequestFilter {

    public static final String HEADER = "X-Ledger";
    private static final Set<String> LOCAL_HOSTS = Set.of("localhost", "127.0.0.1", "[::1]");
    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!LOCAL_HOSTS.contains(hostOf(request.getHeader("Host")))) {
            refuse(response, "Requests must be addressed to localhost.");
            return;
        }
        if (!SAFE_METHODS.contains(request.getMethod().toUpperCase(Locale.ROOT)) && request.getHeader(HEADER) == null) {
            refuse(response, "Missing " + HEADER + " header: only the tool's own page may change anything.");
            return;
        }
        chain.doFilter(request, response);
    }

    static String hostOf(String hostHeader) {
        if (hostHeader == null) {
            return "";
        }
        String h = hostHeader.trim().toLowerCase(Locale.ROOT);
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            return end > 0 ? h.substring(0, end + 1) : h;
        }
        int colon = h.indexOf(':');
        return colon >= 0 ? h.substring(0, colon) : h;
    }

    private static void refuse(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write("{\"code\":\"FORBIDDEN_REQUEST\",\"message\":\"" + message + "\"}");
    }
}
