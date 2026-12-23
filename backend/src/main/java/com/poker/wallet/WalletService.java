package com.poker.wallet;

import com.poker.config.WalletProperties;
import com.poker.exception.ApiException;
import com.poker.operations.OperationsWalletClient;
import com.poker.operations.OperatorSession;
import com.poker.operations.OperatorSessionRepository;
import com.poker.operations.OperatorTransfer;
import com.poker.operations.OperatorTransferService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Mongo ledger with optimistic locking + idempotent keys (Rummy WalletService parity, platform-only).
 */
@Service
public class WalletService {

    private static final Logger log = LoggerFactory.getLogger(WalletService.class);
    private static final int MAX_WRITE_ATTEMPTS = 8;
    private static final int TRANSACTION_HISTORY_LIMIT = 200;

    public static final String PLATFORM_TREASURY = "PLATFORM_TREASURY";
    public static final String TX_GAME_ENTRY_STAKE = "GAME_ENTRY_STAKE";
    public static final String TX_GAME_ENTRY_REFUND = "GAME_ENTRY_REFUND";
    public static final String TX_TABLE_CASH_OUT = "TABLE_CASH_OUT";
    public static final String TX_REBUY = "REBUY";
    public static final String TX_DEPOSIT = "DEPOSIT";
    public static final String TX_PLATFORM_RAKE = "PLATFORM_RAKE";

    private final WalletAccountRepository accountRepository;
    private final WalletTransactionRepository transactionRepository;
    private final WalletProperties walletProperties;
    private final OperatorSessionRepository operatorSessions;
    private final OperationsWalletClient operationsWallet;
    private final OperatorTransferService operatorTransferService;

    public WalletService(
            WalletAccountRepository accountRepository,
            WalletTransactionRepository transactionRepository,
            WalletProperties walletProperties,
            OperatorSessionRepository operatorSessions,
            OperationsWalletClient operationsWallet,
            OperatorTransferService operatorTransferService
    ) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.walletProperties = walletProperties;
        this.operatorSessions = operatorSessions;
        this.operationsWallet = operationsWallet;
        this.operatorTransferService = operatorTransferService;
    }

    public BigDecimal balanceOf(String playerId) {
        var session = operatorSessions.findByPlayerId(playerId);
        if (session.isPresent()) return syncOperatorBalance(playerId, session.get());
        return getOrCreateWallet(playerId).getBalance();
    }

    public boolean isOperatorWageringBlocked(String playerId) {
        return operatorSessions.findByPlayerId(playerId)
                .map(OperatorSession::isWageringBlocked)
                .orElse(false);
    }

    public boolean hasPendingOperatorTransfer(String playerId) {
        return !operatorTransferService.pendingForPlayer(playerId).isEmpty();
    }

    public boolean hasPendingOrConfirmedOperatorTransfer(String tranid) {
        return operatorTransferService.find(tranid)
                .map(t -> t.getState() == OperatorTransfer.State.PENDING || t.isConfirmed())
                .orElse(false);
    }

    public void recoverPendingOperatorTransfers(String playerId) {
        for (OperatorTransfer pending : operatorTransferService.pendingForPlayer(playerId)) {
            operatorTransferService.recover(pending.getId());
        }
    }

    public boolean verifyOrRecoverDebitForRefund(String tranid) {
        Optional<OperatorTransfer> found = operatorTransferService.find(tranid);
        if (found.isEmpty()) {
            return hasTransaction(tranid);
        }
        try {
            OperatorTransfer recovered = operatorTransferService.recover(tranid);
            return recovered.isConfirmed();
        } catch (ApiException failure) {
            if (failure.getStatus() == HttpStatus.BAD_REQUEST || "OPERATOR_SESSION_EXPIRED".equals(failure.getCode())) {
                return false;
            }
            throw failure;
        }
    }

    public WalletAccount getOrCreateWallet(String playerId) {
        WalletAccount account = loadOrCreate(playerId);
        if (operatorSessions.findByPlayerId(playerId).isPresent()) {
            return account;
        }
        ensureStartingBalance(playerId);
        return accountRepository.findByPlayerId(playerId).orElse(account);
    }

    private WalletAccount loadOrCreate(String playerId) {
        Objects.requireNonNull(playerId, "playerId");
        Optional<WalletAccount> existing = accountRepository.findByPlayerId(playerId);
        if (existing.isPresent()) {
            return existing.get();
        }
        try {
            return accountRepository.insert(new WalletAccount(playerId));
        } catch (DuplicateKeyException raced) {
            return accountRepository.findByPlayerId(playerId)
                    .orElseThrow(() -> new IllegalStateException("Wallet for " + playerId + " vanished after duplicate insert"));
        }
    }

    public boolean hasTransaction(String idempotencyKey) {
        return transactionRepository.existsByIdempotencyKey(idempotencyKey)
                || operatorTransferService.find(idempotencyKey).map(OperatorTransfer::isConfirmed).orElse(false);
    }

    public WalletTransaction credit(
            String playerId,
            BigDecimal amount,
            String type,
            String idempotencyKey,
            String gameId,
            String description,
            Map<String, Object> meta
    ) {
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Credit amount must be strictly positive");
        }
        return applyOperatorChange(playerId, amount, type, idempotencyKey, gameId, description, meta, false)
                .orElseGet(() -> applyChange(playerId, amount, type, idempotencyKey, gameId, description, meta));
    }

    /** Records a zero-win settlement for an operator round when a player busts with 0 chips remaining. */
    public Optional<WalletTransaction> settleZeroWin(
            String playerId,
            String idempotencyKey,
            String gameId,
            String description,
            Map<String, Object> meta
    ) {
        return applyOperatorChange(playerId, BigDecimal.ZERO, TX_TABLE_CASH_OUT, idempotencyKey, gameId, description, meta, false);
    }

    public WalletTransaction debit(
            String playerId,
            BigDecimal amount,
            String type,
            String idempotencyKey,
            String gameId,
            String description,
            Map<String, Object> meta
    ) {
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Debit amount must be strictly positive");
        }
        return applyOperatorChange(playerId, amount, type, idempotencyKey, gameId, description, meta, true)
                .orElseGet(() -> applyChange(playerId, amount.negate(), type, idempotencyKey, gameId, description, meta));
    }

    public List<WalletTransaction> getTransactions(String playerId) {
        getOrCreateWallet(playerId);
        var resolved = operatorSessions != null ? operatorSessions.resolvePlayerIds(playerId) : List.<String>of();
        java.util.Collection<String> playerIds = (resolved == null || resolved.isEmpty()) ? List.of(playerId) : resolved;
        if (playerIds.size() <= 1) {
            return transactionRepository.findByPlayerIdOrderByCreatedAtDesc(
                    playerId,
                    PageRequest.of(0, TRANSACTION_HISTORY_LIMIT)
            );
        }
        return transactionRepository.findByPlayerIdInOrderByCreatedAtDesc(
                playerIds,
                PageRequest.of(0, TRANSACTION_HISTORY_LIMIT)
        );
    }

    /** Stamps the assigned tableId onto an existing escrow debit transaction for clear per-table history. */
    public void attachTableId(String idempotencyKey, String tableId) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || tableId == null || tableId.isBlank()) {
            return;
        }
        transactionRepository.findByIdempotencyKey(idempotencyKey).ifPresent(tx -> {
            Map<String, Object> meta = tx.getMetadata() == null
                    ? new java.util.LinkedHashMap<>()
                    : new java.util.LinkedHashMap<>(tx.getMetadata());
            if (!tableId.equals(meta.get("tableId"))) {
                meta.put("tableId", tableId);
                tx.setMetadata(meta);
                transactionRepository.save(tx);
            }
        });
    }

    public WalletTransaction addCash(String playerId, long amount) {
        long max = Math.max(1, walletProperties.getMaxAddCashAmount());
        long pack = amount > 0 ? amount : walletProperties.getAddCashAmount();
        if (pack > max) {
            throw new IllegalArgumentException("Add Cash amount exceeds maximum of " + max);
        }
        String key = "ADD_CASH_" + playerId + "_" + UUID.randomUUID();
        return credit(
                playerId,
                BigDecimal.valueOf(pack),
                TX_DEPOSIT,
                key,
                null,
                "Play-money Add Cash",
                Map.of("source", "cashier")
        );
    }

    private Optional<WalletTransaction> applyOperatorChange(String playerId, BigDecimal amount, String type, String key,
                                                             String gameId, String description, Map<String, Object> meta,
                                                             boolean debit) {
        Optional<OperatorSession> maybeSession = operatorSessions.findByPlayerId(playerId);
        if (maybeSession.isEmpty()) return Optional.empty();
        OperatorSession session = maybeSession.get();
        Optional<WalletTransaction> existing = transactionRepository.findByIdempotencyKey(key);
        if (existing.isPresent()) return existing;
        if (debit && session.isWageringBlocked()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "OPERATOR_SESSION_EXPIRED",
                    "This game session has ended. Return to your operator lobby.");
        }
        boolean refund = type != null && type.contains("REFUND");
        BigDecimal bet = debit || refund ? amount : BigDecimal.ZERO;
        BigDecimal win = debit || refund ? BigDecimal.ZERO : amount;
        String gameType = resolveOperatorGameType(type, debit, refund);
        String roundId = gameId == null || gameId.isBlank() ? key : gameId;
        OperatorTransfer confirmed = operatorTransferService.execute(
                playerId, session, bet, win, gameType, key, roundId
        );
        BigDecimal remote = confirmed.getBalance();
        WalletAccount account = loadOrCreate(playerId);
        BigDecimal before = account.getBalance();
        account.setBalance(remote);
        account.setDepositBalance(remote);
        account.setWinningsBalance(BigDecimal.ZERO);
        account.setBonusBalance(BigDecimal.ZERO);
        account.setUpdatedAt(Instant.now());
        accountRepository.save(account);
        WalletTransaction tx = new WalletTransaction(
                key, playerId, gameId, type, amount, before, remote,
                session.getCurrency(), description, meta
        );
        try {
            return Optional.of(transactionRepository.insert(tx));
        } catch (DuplicateKeyException ignored) {
            return transactionRepository.findByIdempotencyKey(key);
        }
    }

    private static String resolveOperatorGameType(String type, boolean debit, boolean refund) {
        if (refund) {
            return "refund";
        }
        if (debit) {
            if (type != null && (type.contains("COMMISSION") || type.contains("RAKE"))) {
                return "commission";
            }
            if (type != null && type.contains("TIP")) {
                return "tip";
            }
            return "bet";
        }
        return "win";
    }

    private BigDecimal syncOperatorBalance(String playerId, OperatorSession session) {
        try {
            BigDecimal remote = operationsWallet.balance(session.getToken(), session.getPartnerCode());
            WalletAccount account = loadOrCreate(playerId);
            account.setBalance(remote);
            account.setDepositBalance(remote);
            account.setWinningsBalance(BigDecimal.ZERO);
            account.setBonusBalance(BigDecimal.ZERO);
            account.setUpdatedAt(Instant.now());
            accountRepository.save(account);
            return remote;
        } catch (ApiException failure) {
            if ("OPERATOR_SESSION_EXPIRED".equals(failure.getCode()) && !session.isWageringBlocked()) {
                operatorSessions.save(session.blockWagering());
            }
            throw failure;
        }
    }

    private void ensureStartingBalance(String playerId) {
        long starting = walletProperties.getStartingBalance();
        if (starting <= 0 || PLATFORM_TREASURY.equals(playerId)) {
            return;
        }
        String key = "STARTING_" + playerId;
        if (transactionRepository.existsByIdempotencyKey(key)) {
            return;
        }
        try {
            credit(
                    playerId,
                    BigDecimal.valueOf(starting),
                    TX_DEPOSIT,
                    key,
                    null,
                    "Starting play-money balance",
                    Map.of("source", "starting_grant")
            );
        } catch (DuplicateKeyException ignored) {
            // Concurrent first login — already funded.
        }
    }

    private WalletTransaction applyChange(
            String playerId,
            BigDecimal delta,
            String type,
            String idempotencyKey,
            String gameId,
            String description,
            Map<String, Object> meta
    ) {
        Objects.requireNonNull(playerId, "playerId");
        String key = idempotencyKey != null ? idempotencyKey : type + "_" + UUID.randomUUID();

        Optional<WalletTransaction> existing = transactionRepository.findByIdempotencyKey(key);
        if (existing.isPresent()) {
            return existing.get();
        }

        loadOrCreate(playerId);
        // Starting grant must land before the first debit (matchmaking can hit the wallet
        // before the lobby ever calls GET /balance).
        if (!key.startsWith("STARTING_")) {
            ensureStartingBalance(playerId);
        }

        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            try {
                WalletTransaction tx = writeChange(playerId, delta, type, key, gameId, description, meta);
                log.info(
                        "[Wallet] {} {} for player={} ({} -> {}) key={}",
                        delta.signum() >= 0 ? "Credited" : "Debited",
                        delta.abs(),
                        playerId,
                        tx.getBalanceBefore(),
                        tx.getBalanceAfter(),
                        key
                );
                return tx;
            } catch (OptimisticLockingFailureException e) {
                backoff(attempt);
            } catch (DuplicateKeyException e) {
                return transactionRepository.findByIdempotencyKey(key).orElseThrow(() -> e);
            }
        }
        throw new IllegalStateException("Wallet for player " + playerId + " is busy, please retry");
    }

    private WalletTransaction writeChange(
            String playerId,
            BigDecimal delta,
            String type,
            String key,
            String gameId,
            String description,
            Map<String, Object> meta
    ) {
        WalletAccount account = accountRepository.findByPlayerId(playerId)
                .orElseThrow(() -> new IllegalStateException("Wallet not found for " + playerId));
        BigDecimal before = account.getBalance();
        BigDecimal after = before.add(delta);
        if (after.signum() < 0 && !PLATFORM_TREASURY.equals(playerId)) {
            throw new InsufficientBalanceException(
                    "Insufficient balance. Balance: ₹" + before + ", Required: ₹" + delta.negate()
            );
        }
        applyBalanceAdjustment(account, delta, type, playerId);
        account.setUpdatedAt(Instant.now());
        accountRepository.save(account);

        WalletTransaction tx = new WalletTransaction(
                key,
                playerId,
                gameId,
                type,
                delta.abs(),
                before,
                after,
                account.getCurrency(),
                description,
                meta
        );
        try {
            return transactionRepository.insert(tx);
        } catch (DuplicateKeyException e) {
            revertBalance(playerId, delta);
            throw e;
        }
    }

    private void revertBalance(String playerId, BigDecimal delta) {
        for (int attempt = 1; attempt <= MAX_WRITE_ATTEMPTS; attempt++) {
            try {
                WalletAccount account = accountRepository.findByPlayerId(playerId).orElseThrow();
                applyBalanceAdjustment(account, delta.negate(), "REVERT", playerId);
                account.setUpdatedAt(Instant.now());
                accountRepository.save(account);
                return;
            } catch (OptimisticLockingFailureException e) {
                backoff(attempt);
            }
        }
        log.error("[Wallet] RECONCILE REQUIRED: could not revert {} for player {}", delta, playerId);
    }

    private void applyBalanceAdjustment(WalletAccount account, BigDecimal delta, String type, String playerId) {
        if (PLATFORM_TREASURY.equals(playerId)) {
            account.setBalance(account.getBalance().add(delta));
            return;
        }

        if (delta.signum() >= 0) {
            BigDecimal amount = delta;
            if ("GAME_WIN".equalsIgnoreCase(type)
                    || "BOT_HOUSE_WIN".equalsIgnoreCase(type)
                    || TX_TABLE_CASH_OUT.equalsIgnoreCase(type)) {
                account.setWinningsBalance(account.getWinningsBalance().add(amount));
            } else if ("PROMOTIONAL_CREDIT".equalsIgnoreCase(type)
                    || (type != null && type.toUpperCase().contains("BONUS"))) {
                account.setBonusBalance(account.getBonusBalance().add(amount));
            } else {
                account.setDepositBalance(account.getDepositBalance().add(amount));
            }
        } else if ("WITHDRAWAL".equalsIgnoreCase(type)) {
            BigDecimal remaining = delta.abs();
            BigDecimal win = account.getWinningsBalance();
            if (win.signum() > 0) {
                BigDecimal deduct = win.min(remaining);
                account.setWinningsBalance(win.subtract(deduct));
                remaining = remaining.subtract(deduct);
            }
            if (remaining.signum() > 0) {
                BigDecimal dep = account.getDepositBalance();
                BigDecimal deduct = dep.min(remaining);
                account.setDepositBalance(dep.subtract(deduct));
                remaining = remaining.subtract(deduct);
            }
            if (remaining.signum() > 0) {
                account.setBonusBalance(account.getBonusBalance().subtract(remaining));
            }
        } else {
            BigDecimal remaining = delta.abs();
            BigDecimal bonus = account.getBonusBalance();
            if (bonus.signum() > 0) {
                BigDecimal deduct = bonus.min(remaining);
                account.setBonusBalance(bonus.subtract(deduct));
                remaining = remaining.subtract(deduct);
            }
            if (remaining.signum() > 0) {
                BigDecimal dep = account.getDepositBalance();
                BigDecimal deduct = dep.min(remaining);
                account.setDepositBalance(dep.subtract(deduct));
                remaining = remaining.subtract(deduct);
            }
            if (remaining.signum() > 0) {
                account.setWinningsBalance(account.getWinningsBalance().subtract(remaining));
            }
        }
        account.syncTotalBalance();
    }

    private static void backoff(int attempt) {
        try {
            Thread.sleep(5L * attempt + ThreadLocalRandom.current().nextInt(8));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
