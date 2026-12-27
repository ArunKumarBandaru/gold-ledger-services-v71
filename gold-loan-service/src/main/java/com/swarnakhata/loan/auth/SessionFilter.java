package com.swarnakhata.loan.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Every request needs a signed-in session unless it is listed as public. */
@Component
public class SessionFilter extends OncePerRequestFilter {

    private static final Set<String> PUBLIC_PATHS = Set.of("/", "/index.html", "/favicon.ico");

    private final SessionTokens tokens;
    private final List<String> allowedOrigins;

    public SessionFilter(SessionTokens tokens,
                         @Value("${app.allowed-origins:http://localhost:8082,http://127.0.0.1:8082}") String origins) {
        this.tokens = tokens;
        this.allowedOrigins = List.of(origins.split("\\s*,\\s*"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (origin != null) {
            String self = request.getScheme() + "://" + request.getHeader("Host");
            if (!origin.equals(self) && !allowedOrigins.contains(origin)) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Origin not allowed");
                return;
            }
            response.setHeader("Access-Control-Allow-Origin", origin);
            response.setHeader("Access-Control-Allow-Credentials", "true");
            response.setHeader("Vary", "Origin");
        }
        if ("OPTIONS".equals(request.getMethod())) {
            response.setHeader("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
            response.setHeader("Access-Control-Allow-Headers", "Content-Type");
            response.setStatus(HttpServletResponse.SC_OK);
            return;
        }

        String path = request.getServletPath() + (request.getPathInfo() == null ? "" : request.getPathInfo());
        if (PUBLIC_PATHS.contains(path)) {
            chain.doFilter(request, response);
            return;
        }

        SessionTokens.Session session = tokens.verify(cookieValue(request));
        if (session == null) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Please sign in");
            return;
        }
        if (isAdminOnly(request.getMethod(), path) && !"ADMIN".equalsIgnoreCase(session.role())) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Admin access required");
            return;
        }
        request.setAttribute("skRole", session.role().toUpperCase());
        chain.doFilter(signedInAs(request, session.username()), response);
    }

    private boolean isAdminOnly(String method, String path) {
        return ("POST".equals(method) && path.equals("/api/loans"))
                || path.startsWith("/api/loans/backup/") || path.startsWith("/api/loans/customer/")
                || path.equals("/api/loans/audit-logs") || path.equals("/api/loans/deleted-records")
                || path.endsWith("/delete-otp") || path.endsWith("/delete-confirm") || path.startsWith("/api/loans/alerts")
                || path.endsWith("/review-approve") || path.endsWith("/box-bag")
                || path.endsWith("/details") || path.endsWith("/taking-back-date");
    }

    private static String cookieValue(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (Cookie c : request.getCookies()) {
            if (SessionTokens.COOKIE.equals(c.getName())) return c.getValue();
        }
        return null;
    }

    /** Audit fields come from the session, so the browser cannot claim to be someone else. */
    private static HttpServletRequest signedInAs(HttpServletRequest request, String username) {
        return new HttpServletRequestWrapper(request) {
            private boolean isUserParam(String name) {
                return "performedBy".equals(name) || "username".equals(name);
            }

            @Override
            public String getParameter(String name) {
                return isUserParam(name) ? username : super.getParameter(name);
            }

            @Override
            public String[] getParameterValues(String name) {
                return isUserParam(name) ? new String[]{username} : super.getParameterValues(name);
            }

            @Override
            public Map<String, String[]> getParameterMap() {
                Map<String, String[]> map = new HashMap<>(super.getParameterMap());
                map.put("performedBy", new String[]{username});
                map.put("username", new String[]{username});
                return map;
            }
        };
    }
}
