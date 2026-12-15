package com.poker.wallet;

import com.poker.config.WalletProperties;
import com.poker.exception.ApiException;
import com.poker.exception.ErrorCodes;
import com.poker.operations.OperatorSession;
import com.poker.operations.OperatorSessionRepository;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Player wallet API (Rummy parity): balance + history. Add Cash tops up play money in-app
 * (no external operator cashier in this play-money build).
 */
@RestController
@RequestMapping("/api/wallet")
@Tag(name = "Wallet")
@SecurityRequirement(name = "bearer-jwt")
public class WalletController {

    private static final long MAX_GUEST_ADD_CASH_FLOOR = 100_000L;

    private final WalletService walletService;
    private final WalletProperties walletProperties;
    private final OperatorSessionRepository operatorSessions;
    private final String adminApiKey;

    public WalletController(WalletService walletService, WalletProperties walletProperties,
                            OperatorSessionRepository operatorSessions) {
        this(walletService, walletProperties, operatorSessions, "");
    }

    @Autowired
    public WalletController(WalletService walletService, WalletProperties walletProperties,
                            OperatorSessionRepository operatorSessions,
                            @Value("${ADMIN_API_KEY:}") String adminApiKey) {
        this.walletService = walletService;
        this.walletProperties = walletProperties;
        this.operatorSessions = operatorSessions;
        this.adminApiKey = adminApiKey == null ? "" : adminApiKey;
    }

    @GetMapping("/balance")
    public ResponseEntity<Map<String, Object>> getBalance(@AuthenticationPrincipal Jwt jwt) {
        String owner = jwt.getSubject();
        OperatorSession operator = operatorSessions.findByPlayerId(owner).orElse(null);
        BigDecimal balance = walletService.balanceOf(owner);
        WalletAccount account = walletService.getOrCreateWallet(owner);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("playerId", owner);
        body.put("balance", balance);
        body.put("depositBalance", account.getDepositBalance());
        body.put("winningsBalance", account.getWinningsBalance());
        body.put("bonusBalance", account.getBonusBalance());
        body.put("withdrawableBalance", account.getWinningsBalance());
        body.put("currency", operator == null ? WalletAccount.CURRENCY : operator.getCurrency());
        body.put("mode", operator == null ? "guest" : "operator");
        body.put("readOnly", operator != null);
        body.put("addCashAmount", operator == null ? walletProperties.getAddCashAmount() : 0L);
        body.put("cashierUrl", null);
        return ResponseEntity.ok(body);
    }

    @GetMapping("/transactions")
    public ResponseEntity<List<WalletTransaction>> getTransactions(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok(walletService.getTransactions(jwt.getSubject()));
    }

    @PostMapping("/add-cash")
    public ResponseEntity<Map<String, Object>> addCash(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) Map<String, Object> body
    ) {
        if (operatorSessions.findByPlayerId(jwt.getSubject()).isPresent()) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCodes.FORBIDDEN,
                    "Operator balances can only be funded through the operator cashier.");
        }
        long amount = walletProperties.getAddCashAmount();
        if (body != null && body.get("amount") != null) {
            try {
                if (!(body.get("amount") instanceof Number)) throw new NumberFormatException();
                amount = new BigDecimal(body.get("amount").toString()).longValueExact();
            } catch (ArithmeticException | NumberFormatException invalidAmount) {
                throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.BAD_REQUEST,
                        "Add Cash amount must be a positive whole number.");
            }
        }
        long maxAllowed = Math.max(walletProperties.getAddCashAmount(), MAX_GUEST_ADD_CASH_FLOOR);
        if (amount <= 0 || amount > maxAllowed) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.BAD_REQUEST,
                    "Add Cash amount must be between 1 and " + maxAllowed + ".");
        }
        WalletTransaction tx = walletService.addCash(jwt.getSubject(), amount);
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("transaction", tx);
        response.put("balance", walletService.balanceOf(jwt.getSubject()));
        return ResponseEntity.ok(response);
    }

    @GetMapping("/platform-revenue")
    public ResponseEntity<Map<String, Object>> platformRevenue(
            @RequestHeader(value = "X-Admin-Key", required = false) String suppliedKey
    ) {
        byte[] expected = adminApiKey.getBytes(StandardCharsets.UTF_8);
        if (expected.length < 32 || suppliedKey == null
                || !MessageDigest.isEqual(expected, suppliedKey.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "OPERATIONS_ADMIN_REQUIRED",
                    "Operations access is unavailable to this caller.");
        }
        BigDecimal balance = walletService.balanceOf(WalletService.PLATFORM_TREASURY);
        List<WalletTransaction> recent = walletService.getTransactions(WalletService.PLATFORM_TREASURY);
        List<WalletTransaction> rake = recent.stream()
                .filter(t -> WalletService.TX_PLATFORM_RAKE.equals(t.getTransactionType()))
                .toList();
        BigDecimal recentRake = rake.stream()
                .map(WalletTransaction::getAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return ResponseEntity.ok(Map.of(
                "treasuryBalance", balance,
                "recentRakeCollected", recentRake,
                "rakeRate", walletProperties.getRakeRate(),
                "currency", WalletAccount.CURRENCY,
                "treasuryPlayerId", WalletService.PLATFORM_TREASURY,
                "recentRakeTransactions", rake.stream().limit(20).toList()
        ));
    }
}
