package com.example.event.config.security.jwt;

import com.example.event.config.security.user.CustomUserDetails;
import com.example.event.config.security.user.CustomUserDetailsService;
import com.example.event.constant.ErrorCode;
import com.example.event.dto.response.ErrorResponse;
import com.example.event.exception.JwtAuthenticationException;
import com.example.event.service.SessionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.util.Pair;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.security.sasl.AuthenticationException;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

@Component
@RequiredArgsConstructor
public class JwtTokenFilter extends OncePerRequestFilter {
    private final CustomUserDetailsService customUserDetailsService;
    private final SessionService sessionService;
    private final JwtUtils jwtUtils;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            final String authHeader = request.getHeader("Authorization");
            if (authHeader != null && authHeader.startsWith("Bearer ")) {
                final String token = authHeader.substring(7).trim();
                final Claims claims = jwtUtils.extractAllClaims(token);
                final String username = claims.getSubject();
                final String sid = (String) claims.get("sid");
                final String type = claims.get("type", String.class);
                final String rv = claims.get("rv", String.class);
                final String tv = claims.get("tv", String.class);
                if (!type.equalsIgnoreCase("access")) {
                    throw new AccessDeniedException(ErrorCode.TOKEN_TYPE_INVALID.getMessage());
                }
                if (sessionService.isBlackList(sid)) {
                    throw new JwtAuthenticationException(ErrorCode.TOKEN_INVALID);
                }
                if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
                    CustomUserDetails customUserDetails = (CustomUserDetails) customUserDetailsService.loadUserByUsername(username);
                    Long permissionVer = customUserDetails.getUser().getRole().getPermissionVersion();
                    Long jwtPermissionVer = Long.parseLong(rv.split(":")[1]);
                    if (!permissionVer.equals(jwtPermissionVer)) {
                        throw new JwtAuthenticationException(ErrorCode.TOKEN_INVALID);
                    }
                    Integer userTokenVersion = customUserDetails.getUser().getTokenVersion();
                    if (tv != null && !userTokenVersion.toString().equals(tv)) {
                        throw new JwtAuthenticationException(ErrorCode.TOKEN_INVALID);
                    }
                    if (jwtUtils.validateToken(token)) {
                        UsernamePasswordAuthenticationToken authenticationToken =
                                new UsernamePasswordAuthenticationToken(customUserDetails, null,
                                        customUserDetails.getAuthorities());
                        authenticationToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                        SecurityContextHolder.getContext().setAuthentication(authenticationToken);
                    }
                }
            } else if (isByPassToken(request)) {
                filterChain.doFilter(request, response);
                return;
            }
        } catch (JwtAuthenticationException e) {
            if (e.getErrorCode() != ErrorCode.TOKEN_EXPIRED && isByPassToken(request)) {
                filterChain.doFilter(request, response);
                return;
            }
            response.setContentType("application/json");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            ErrorResponse errorResponse = ErrorResponse.builder()
                    .code(e.getErrorCode().name())
                    .status(HttpStatus.UNAUTHORIZED.value())
                    .message(e.getMessage())
                    .path(request.getRequestURI())
                    .timestamp(LocalDateTime.now())
                    .build();
            ObjectMapper mapper = new ObjectMapper();
            mapper.registerModule(new JavaTimeModule());
            String json = mapper.writeValueAsString(errorResponse);
            response.getWriter().write(json);
            return;
        } catch (AuthenticationException | AccessDeniedException e) {
            if (isByPassToken(request)) {
                filterChain.doFilter(request, response);
                return;
            }
            throw e;
        } catch (Exception e) {
            response.setContentType("application/json");
            response.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            ErrorResponse errorResponse = ErrorResponse.builder()
                    .code(HttpStatus.INTERNAL_SERVER_ERROR.name())
                    .status(HttpStatus.INTERNAL_SERVER_ERROR.value())
                    .message(e.getMessage())
                    .path(request.getRequestURI())
                    .timestamp(LocalDateTime.now())
                    .build();
            ObjectMapper mapper = new ObjectMapper();
            mapper.registerModule(new JavaTimeModule());
            String json = mapper.writeValueAsString(errorResponse);
            response.getWriter().write(json);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private boolean isByPassToken(HttpServletRequest request) {
        String path = request.getServletPath();
        AntPathMatcher pathMatcher = new AntPathMatcher();

        if (path.startsWith("/ws")
                || path.startsWith("/topic")
                || path.startsWith("/app")) {
            return true;
        }

        List<Pair<String, String>> bypassTokens = new ArrayList<>(Arrays.asList(
                Pair.of("/auth/login", "POST"),
                Pair.of("/auth/refresh-token", "POST"),
                Pair.of("/auth/callback/google", "GET"),
                Pair.of("/auth/google/url", "GET"),
                Pair.of("/auth/signup", "POST"),
                Pair.of("/auth/verify", "GET"),
                Pair.of("/auth/resend-verify", "POST"),
                Pair.of("/auth/forgot-password/**", "POST"),

                Pair.of("/categories", "GET"),
                Pair.of("/provinces", "GET"),
                Pair.of("/events/public/search", "GET"),
                Pair.of("/events/trending", "GET"),
                Pair.of("/events/recommendations", "GET"),
                Pair.of("/events/*/info", "GET"),
                Pair.of("/payments/vnpay-callback", "GET"),
                Pair.of("/payments/zalopay-callback", "GET"),
                Pair.of("/comments/event/*", "GET"),
                Pair.of("/comments/*/replies", "GET")
        ));

        return bypassTokens.stream().anyMatch(
                pair -> pair.getSecond().equals(request.getMethod())
                        && pathMatcher.match(pair.getFirst(), path)
        );
    }
}
