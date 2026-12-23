package com.poker.security;

import com.poker.config.GeoProperties;
import com.poker.exception.ApiException;
import com.poker.operations.OperatorSessionRepository;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.Locale;
import java.util.Set;

@Service
public class GeoComplianceService {

    private static final Set<String> UNKNOWN_CODES = Set.of("", "XX", "T1", "UNKNOWN");
    private static final String[] COUNTRY_HEADERS = {
            "CF-IPCountry",
            "X-Country-Code",
            "CloudFront-Viewer-Country"
    };

    private final GeoProperties properties;
    private final OperatorSessionRepository operatorSessions;

    @Autowired
    public GeoComplianceService(
            GeoProperties properties,
            @Autowired(required = false) OperatorSessionRepository operatorSessions
    ) {
        this.properties = properties;
        this.operatorSessions = operatorSessions;
    }

    public String resolveCountry(HttpServletRequest request) {
        if (request == null || !isTrustedProxy(request.getRemoteAddr())) {
            return null;
        }
        for (String header : COUNTRY_HEADERS) {
            String raw = request.getHeader(header);
            if (raw != null && !raw.isBlank()) {
                String code = raw.trim().toUpperCase(Locale.ROOT);
                if (!UNKNOWN_CODES.contains(code)) {
                    return code;
                }
            }
        }
        return null;
    }

    public boolean isTrustedProxy(String remoteAddr) {
        if (remoteAddr == null || remoteAddr.isBlank()) {
            return false;
        }
        Set<String> trusted = properties.getTrustedProxies();
        return trusted != null && trusted.contains(remoteAddr.trim());
    }

    public void checkRequest(HttpServletRequest request) {
        if (request == null || !properties.isEnabled()) {
            return;
        }
        String path = request.getRequestURI();
        String method = request.getMethod();
        if (!isProtectedPath(path) || isCashOutPath(method, path)) {
            return;
        }
        String country = resolveCountry(request);
        if (country != null && properties.getBlockedCountries().contains(country)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "GEO_BLOCKED",
                    "Poker services are not available in your region.");
        }
        if (country == null && properties.isBlockUnknownOnRealMoney() && isRealMoneyContext(path)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "GEO_UNKNOWN",
                    "Unable to verify your region for real-money play.");
        }
    }

    public static boolean isCashOutPath(String method, String path) {
        if (!"POST".equalsIgnoreCase(method) || path == null) {
            return false;
        }
        return (path.startsWith("/api/tables/") && path.endsWith("/leave"))
                || (path.startsWith("/api/tournaments/") && path.endsWith("/withdraw"));
    }

    public static boolean isProtectedPath(String path) {
        if (path == null) {
            return false;
        }
        return "/api/auth/launch".equals(path)
                || path.startsWith("/api/tables")
                || path.startsWith("/api/tournaments")
                || path.startsWith("/api/tournament-tables")
                || path.startsWith("/api/matchmaking")
                || path.startsWith("/api/wallet")
                || path.startsWith("/ws");
    }

    private boolean isRealMoneyContext(String path) {
        if ("/api/auth/launch".equals(path) || path.startsWith("/api/wallet/operator")) {
            return true;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth.getName() == null) {
            return false;
        }
        return operatorSessions != null && operatorSessions.findByPlayerId(auth.getName()).isPresent();
    }
}
