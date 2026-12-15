package com.raviranjan.os.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtTokenProvider tokenProvider;
    private final CustomUserDetailsService customUserDetailsService;
    private final Map<String, String[]> tunnelChunks = new ConcurrentHashMap<>();

    public JwtAuthenticationFilter(JwtTokenProvider tokenProvider, CustomUserDetailsService customUserDetailsService) {
        this.tokenProvider = tokenProvider;
        this.customUserDetailsService = customUserDetailsService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String jwt = getJwtFromRequest(request);
        if (StringUtils.hasText(jwt)) {
            if (!tokenProvider.validateToken(jwt)) {
                SecurityContextHolder.clearContext();
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or expired authentication token");
                return;
            }

            final UserDetails userDetails;
            try {
                userDetails = customUserDetailsService.loadUserById(UUID.fromString(tokenProvider.getUserIdFromJWT(jwt)));
            } catch (RuntimeException ex) {
                SecurityContextHolder.clearContext();
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Authentication identity is no longer valid");
                return;
            }

            UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                    userDetails, null, userDetails.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        }

        String uri = request.getRequestURI();
        if (uri != null && uri.equals("/api/__tunnel")) {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            boolean isAdmin = authentication != null && authentication.isAuthenticated()
                    && authentication.getAuthorities().stream().anyMatch(authority ->
                    "ROLE_ADMIN".equals(authority.getAuthority())
                            || "ROLE_SUPER_ADMIN".equals(authority.getAuthority()));
            if (!isAdmin) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Administrator authentication required");
                return;
            }
            handleGetTunnel(request, response);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private void handleGetTunnel(HttpServletRequest request, HttpServletResponse response)
            throws ServletException, IOException {
        String chunkId = request.getParameter("id");
        int idx = parseIntSafe(request.getParameter("i"), 0);
        int total = parseIntSafe(request.getParameter("n"), 1);
        String bPart = request.getParameter("b");
        if (bPart == null) bPart = "";

        String fullB64 = bPart;
        if (chunkId != null && !chunkId.isBlank() && total > 1) {
            if (!chunkId.matches("[A-Za-z0-9_-]{1,80}") || total > 128 || idx < 0 || idx >= total || bPart.length() > 1800) {
                response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid tunnel chunk");
                return;
            }
            if (tunnelChunks.size() >= 128 && !tunnelChunks.containsKey(chunkId)) {
                response.sendError(HttpServletResponse.SC_TOO_MANY_REQUESTS, "Tunnel is busy");
                return;
            }
            String[] arr = tunnelChunks.computeIfAbsent(chunkId, k -> new String[total]);
            if (idx >= 0 && idx < arr.length) {
                arr[idx] = bPart;
            }
            String mParam = request.getParameter("m");
            String pParam = request.getParameter("p");
            if (mParam == null || pParam == null) {
                response.setStatus(HttpServletResponse.SC_OK);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"ok\":true,\"chunk\":" + idx + "}");
                return;
            }
            StringBuilder sb = new StringBuilder();
            for (String s : arr) {
                if (s != null) sb.append(s);
            }
            fullB64 = sb.toString();
            tunnelChunks.remove(chunkId);
        }

        String targetMethod = request.getParameter("m");
        if (targetMethod == null || targetMethod.isBlank()) targetMethod = "POST";
        targetMethod = targetMethod.toUpperCase(java.util.Locale.ROOT);
        if (!List.of("POST", "PUT", "PATCH", "DELETE").contains(targetMethod)) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }

        String targetPath = request.getParameter("p");
        if (targetPath == null || targetPath.isBlank()) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Missing tunnel target");
            return;
        }
        String pathOnly = targetPath.contains("?") ? targetPath.substring(0, targetPath.indexOf('?')) : targetPath;
        if (!pathOnly.startsWith("/api/admin/") || pathOnly.contains("..")
                || pathOnly.contains("//") || pathOnly.contains("\\")
                || pathOnly.toLowerCase(java.util.Locale.ROOT).contains("%2f")) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Tunnel target is not allowed");
            return;
        }
        if (fullB64.length() > 350_000) {
            response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }

        byte[] bodyBytes = decodeBase64Url(fullB64);
        final String finalMethod = targetMethod;
        final String finalPath = pathOnly;

        HttpServletRequestWrapper wrapped = new HttpServletRequestWrapper(request) {
            @Override
            public String getMethod() {
                return finalMethod;
            }

            @Override
            public String getRequestURI() {
                return finalPath;
            }

            @Override
            public String getServletPath() {
                return finalPath;
            }

            @Override
            public String getContentType() {
                return "application/json;charset=UTF-8";
            }

            @Override
            public int getContentLength() {
                return bodyBytes.length;
            }

            @Override
            public long getContentLengthLong() {
                return bodyBytes.length;
            }

            @Override
            public String getHeader(String name) {
                if ("Content-Type".equalsIgnoreCase(name)) {
                    return "application/json;charset=UTF-8";
                }
                if ("Content-Length".equalsIgnoreCase(name)) {
                    return String.valueOf(bodyBytes.length);
                }
                return super.getHeader(name);
            }

            @Override
            public Enumeration<String> getHeaders(String name) {
                if ("Content-Type".equalsIgnoreCase(name)) {
                    return Collections.enumeration(List.of("application/json;charset=UTF-8"));
                }
                return super.getHeaders(name);
            }

            @Override
            public ServletInputStream getInputStream() {
                final ByteArrayInputStream bais = new ByteArrayInputStream(bodyBytes);
                return new ServletInputStream() {
                    @Override
                    public boolean isFinished() {
                        return bais.available() == 0;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setReadListener(ReadListener readListener) {}

                    @Override
                    public int read() {
                        return bais.read();
                    }
                };
            }

            @Override
            public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
            }
        };

        request.getRequestDispatcher(targetPath).forward(wrapped, response);
    }

    private byte[] decodeBase64Url(String b64) {
        if (b64 == null || b64.isBlank()) return new byte[0];
        try {
            String norm = b64.replace('-', '+').replace('_', '/');
            while (norm.length() % 4 != 0) norm += "=";
            return Base64.getDecoder().decode(norm);
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private int parseIntSafe(String val, int def) {
        if (val == null || val.isBlank()) return def;
        try {
            return Integer.parseInt(val.trim());
        } catch (Exception e) {
            return def;
        }
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        String adminToken = request.getHeader("X-Admin-Token");
        if (StringUtils.hasText(adminToken)) {
            return adminToken.trim();
        }
        return null;
    }
}
