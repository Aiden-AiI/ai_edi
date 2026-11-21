package com.yt.ai.trigger.http;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;
import java.util.Locale;
import java.util.Set;

/** Reject before DispatcherServlet can parse form parameters or spool multipart files. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public final class LegacyInboundFilter extends OncePerRequestFilter {
    private static final Set<String> ROUTES = Set.of("/as2", "/as2/receive", "/api/shadow/inbound");
    private final LegacyInboundAccess access;

    public LegacyInboundFilter(LegacyInboundAccess access) { this.access = access; }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !ROUTES.contains(UrlPathHelper.defaultInstance.getPathWithinApplication(request));
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                               FilterChain chain) throws ServletException, IOException {
        try {
            access.authorize(request);
            access.checkDeclaredLength(request);
        } catch (ResponseStatusException failure) {
            reject(response, failure.getStatusCode().value());
            return;
        }
        String type = request.getContentType();
        if (type != null) {
            type = type.toLowerCase(Locale.ROOT);
            if (type.startsWith("multipart/") || type.startsWith("application/x-www-form-urlencoded")) {
                reject(response, 415);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, int status) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + status
                + "\",\"info\":\"Legacy inbound request rejected; use /api/as2/receive for AS2\",\"data\":null}");
    }
}
