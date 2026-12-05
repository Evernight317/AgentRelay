package dev.agentrelay.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.agentrelay.config.SecurityProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

@Component
public class AuthenticationFilter extends OncePerRequestFilter {
    public static final String TENANT_ATTRIBUTE = AuthenticationFilter.class.getName() + ".tenant";

    private final SecurityProperties properties;
    private final ObjectMapper objectMapper;

    public AuthenticationFilter(SecurityProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/api/v1/") && !path.startsWith("/internal/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.startsWith("/api/v1/")) {
            String supplied = request.getHeader("X-API-Key");
            String tenant = findTenant(supplied);
            if (tenant == null) {
                unauthorized(response, "A valid X-API-Key is required");
                return;
            }
            request.setAttribute(TENANT_ATTRIBUTE, tenant);
        } else {
            String supplied = request.getHeader("X-Worker-Token");
            if (!matches(supplied, properties.getWorkerToken())) {
                unauthorized(response, "A valid X-Worker-Token is required");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private String findTenant(String supplied) {
        if (supplied == null) return null;
        for (Map.Entry<String, String> entry : properties.getApiKeys().entrySet()) {
            if (matches(supplied, entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean matches(String supplied, String expected) {
        if (supplied == null || expected == null || expected.isEmpty()) return false;
        return MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }

    private void unauthorized(HttpServletResponse response, String detail) throws IOException {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, detail);
        problem.setTitle("Authentication required");
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(), problem);
    }
}
