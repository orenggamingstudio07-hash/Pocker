package com.poker.game.engine;

import com.poker.config.BuyInLimitProperties;
import com.poker.entity.User;
import com.poker.exception.ApiException;
import com.poker.support.AbstractMongoTest;
import com.poker.tournament.dto.BlindLevelRequest;
import com.poker.tournament.dto.CreateTournamentRequest;
import com.poker.tournament.entity.*;
import com.poker.tournament.service.TournamentRegistrationService;
import com.poker.tournament.service.TournamentService;
import com.poker.wallet.BuyInLimitService;
import com.poker.wallet.BuyInLimitUsage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@ActiveProfiles("test")
class Step4MongoIntegrationTest extends AbstractMongoTest {

    @Autowired
    private MongoTemplate mongoTemplate;
    @Autowired
    private TournamentRegistrationService tournamentRegistrationService;
    @Autowired
    private TournamentService tournamentService;
    @Autowired
    private ConfigurableApplicationContext applicationContext;

    @Test
    void buyInLimits_concurrentRequestsAgainstRealMongoDb_neverExceedDailyOrMonthlyLimit() throws Exception {
        BuyInLimitProperties props = new BuyInLimitProperties();
        props.setDailyLimit(2000);
        props.setMonthlyLimit(5000);
        props.setTimeZone("UTC");
        BuyInLimitService limits = new BuyInLimitService(props, mongoTemplate, Clock.fixed(
                Instant.parse("2026-12-23T12:00:00Z"), ZoneOffset.UTC));

        String playerId = "mongo-conc-" + UUID.randomUUID();
        int threads = 8;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(threads)) {
            var futures = new ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        limits.reserveBuyIn(playerId, 1000);
                        succeeded.incrementAndGet();
                    } catch (ApiException ex) {
                        assertEquals("BUY_IN_LIMIT_EXCEEDED", ex.getCode());
                        rejected.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (var f : futures) {
                f.get();
            }
        }
        assertEquals(2, succeeded.get());
        assertEquals(6, rejected.get());

        BuyInLimitUsage daily = mongoTemplate.findById(playerId + ":DAILY:2026-12-23", BuyInLimitUsage.class);
        BuyInLimitUsage monthly = mongoTemplate.findById(playerId + ":MONTHLY:2026-12", BuyInLimitUsage.class);
        assertEquals(2000L, daily.getUsedAmount());
        assertEquals(2000L, monthly.getUsedAmount());
    }

    @Test
    void buyInLimits_failedDebitRefundAndWithdrawalAcrossUtcDayChange_againstRealMongoDb() {
        BuyInLimitProperties props = new BuyInLimitProperties();
        props.setDailyLimit(2000);
        props.setMonthlyLimit(3000);
        props.setTimeZone("UTC");

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-23T23:59:59Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        BuyInLimitService limits = new BuyInLimitService(props, mongoTemplate, mutableClock);
        String playerId = "mongo-day-" + UUID.randomUUID();

        // Day 1 (23:59:59Z): reserve 1000 (succeeds) and reserve 1000 for a buy-in whose debit fails after midnight
        Instant day1ReserveTime = now.get();
        limits.reserveBuyIn(playerId, 1000);
        BuyInLimitService.BuyInReservation failedDebitReservation = limits.reserveBuyIn(playerId, 1000);

        // Cross UTC midnight to Day 2 (00:00:01Z)
        now.set(Instant.parse("2026-12-24T00:00:01Z"));

        // 1. Failed debit on Day 2 releases the exact Day 1 reservation cleanly
        limits.releaseBuyIn(failedDebitReservation);
        assertEquals(1000L, mongoTemplate.findById(playerId + ":DAILY:2026-12-23", BuyInLimitUsage.class).getUsedAmount());
        assertEquals(1000L, mongoTemplate.findById(playerId + ":MONTHLY:2026-12", BuyInLimitUsage.class).getUsedAmount());

        // 2. Day 2 has its full 2000 daily quota available (monthly remaining = 2000)
        limits.reserveBuyIn(playerId, 2000);
        assertEquals("BUY_IN_LIMIT_EXCEEDED",
                assertThrows(ApiException.class, () -> limits.reserveBuyIn(playerId, 1)).getCode());

        // 3. Refund/withdrawal on Day 2 of the Day 1 entry (reservedAt = day1ReserveTime) frees monthly quota
        // without corrupting Day 2's daily usage
        limits.releaseBuyIn(playerId, 1000, day1ReserveTime);
        assertEquals(0L, mongoTemplate.findById(playerId + ":DAILY:2026-12-23", BuyInLimitUsage.class).getUsedAmount());
        assertEquals(2000L, mongoTemplate.findById(playerId + ":DAILY:2026-12-24", BuyInLimitUsage.class).getUsedAmount());
        assertEquals(2000L, mongoTemplate.findById(playerId + ":MONTHLY:2026-12", BuyInLimitUsage.class).getUsedAmount());
    }

    @Test
    void tournamentRegistrationVirtualChips_doNotCountAgainstBuyInLimit() {
        mongoTemplate.remove(new Query(), BuyInLimitUsage.class);

        UUID userId = UUID.randomUUID();
        mongoTemplate.insert(new User(userId, "tourney_" + userId.toString().substring(0, 6), userId + "@local", "hash"));
        UUID organizerId = UUID.randomUUID();
        Instant now = Instant.now();
        var created = tournamentService.create(organizerId, new CreateTournamentRequest(
                "Virtual Chips Tourney",
                "Free chips",
                null,
                TournamentStartMode.SCHEDULED,
                TournamentTableMode.SINGLE_TABLE,
                TournamentVisibility.PUBLIC,
                6,
                2,
                6,
                500_000,
                now.minusSeconds(60),
                now.plusSeconds(3600),
                now.plusSeconds(7200),
                null,
                List.of(new BlindLevelRequest(1, 10, 20, 0, 300, false))
        ));
        tournamentService.transition(created.id(), TournamentStatus.REGISTRATION_OPEN);

        tournamentRegistrationService.register(created.id(), userId);

        // Tournament virtual chips must NOT create any BuyInLimitUsage record
        assertEquals(0, mongoTemplate.findAll(BuyInLimitUsage.class).size());
    }

    @Test
    void realMoneyUsageSurvivesRestartWithRealMoneyDisabledThenReEnabled_dailyAndMonthlyStillApply() {
        BuyInLimitProperties props = new BuyInLimitProperties();
        props.setDailyLimit(2000);
        props.setMonthlyLimit(3000);
        props.setTimeZone("UTC");

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-23T12:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };

        String playerId = "mongo-restart-" + UUID.randomUUID();
        BuyInLimitService beforeRestart = new BuyInLimitService(props, mongoTemplate, mutableClock);
        beforeRestart.reserveBuyIn(playerId, 1500);

        // Simulate restart while real-money is disabled (ApplicationReadyEvent fires)
        applicationContext.publishEvent(new ApplicationReadyEvent(
                new SpringApplication(Step4MongoIntegrationTest.class), new String[0], applicationContext, Duration.ofMillis(1)));

        // Re-enable real-money and create a fresh service instance backed by MongoDB
        BuyInLimitService afterRestart = new BuyInLimitService(props, mongoTemplate, mutableClock);
        assertEquals("BUY_IN_LIMIT_EXCEEDED",
                assertThrows(ApiException.class, () -> afterRestart.reserveBuyIn(playerId, 600)).getCode());
        afterRestart.reserveBuyIn(playerId, 500); // 1500 + 500 = 2000 daily limit

        // Cross UTC day change: monthly usage (2000) must also have survived
        now.set(Instant.parse("2026-12-24T12:00:00Z"));
        assertEquals("BUY_IN_LIMIT_EXCEEDED",
                assertThrows(ApiException.class, () -> afterRestart.reserveBuyIn(playerId, 1100)).getCode());
        afterRestart.reserveBuyIn(playerId, 1000); // 2000 + 1000 = 3000 monthly limit
    }
}
