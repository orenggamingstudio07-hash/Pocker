package com.poker.wallet;

import com.poker.config.BuyInLimitProperties;
import com.poker.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class BuyInLimitService {

    private final BuyInLimitProperties properties;
    private final MongoTemplate mongoTemplate;
    private final Clock clock;
    private final Map<String, Long> inMemoryUsage = new ConcurrentHashMap<>();
    private final Map<String, Object> inMemoryLocks = new ConcurrentHashMap<>();

    @Autowired
    public BuyInLimitService(
            BuyInLimitProperties properties,
            @Autowired(required = false) MongoTemplate mongoTemplate
    ) {
        this(properties, mongoTemplate, Clock.systemUTC());
    }

    public BuyInLimitService(BuyInLimitProperties properties, MongoTemplate mongoTemplate, Clock clock) {
        this.properties = properties;
        this.mongoTemplate = mongoTemplate;
        this.clock = clock;
    }

    public ZoneId zoneId() {
        return ZoneId.of(properties.getTimeZone());
    }

    public void reserveBuyIn(String playerId, long amount) {
        if (playerId == null || playerId.isBlank() || amount <= 0) {
            return;
        }
        ZoneId zone = zoneId();
        String dailyKey = LocalDate.now(clock.withZone(zone)).toString();
        String monthlyKey = YearMonth.now(clock.withZone(zone)).toString();
        String dailyId = playerId + ":DAILY:" + dailyKey;
        String monthlyId = playerId + ":MONTHLY:" + monthlyKey;

        if (mongoTemplate != null) {
            reserveMongo(dailyId, playerId, "DAILY", dailyKey, amount, properties.getDailyLimit());
            try {
                reserveMongo(monthlyId, playerId, "MONTHLY", monthlyKey, amount, properties.getMonthlyLimit());
            } catch (RuntimeException ex) {
                releaseMongo(dailyId, amount);
                throw ex;
            }
            return;
        }

        Object lock = inMemoryLocks.computeIfAbsent(playerId, k -> new Object());
        synchronized (lock) {
            long dailyUsed = inMemoryUsage.getOrDefault(dailyId, 0L);
            if (dailyUsed + amount > properties.getDailyLimit()) {
                throw limitExceeded("Daily buy-in limit exceeded (" + properties.getTimeZone() + ").");
            }
            long monthlyUsed = inMemoryUsage.getOrDefault(monthlyId, 0L);
            if (monthlyUsed + amount > properties.getMonthlyLimit()) {
                throw limitExceeded("Monthly buy-in limit exceeded (" + properties.getTimeZone() + ").");
            }
            inMemoryUsage.put(dailyId, dailyUsed + amount);
            inMemoryUsage.put(monthlyId, monthlyUsed + amount);
        }
    }

    public void releaseBuyIn(String playerId, long amount) {
        if (playerId == null || playerId.isBlank() || amount <= 0) {
            return;
        }
        ZoneId zone = zoneId();
        String dailyId = playerId + ":DAILY:" + LocalDate.now(clock.withZone(zone));
        String monthlyId = playerId + ":MONTHLY:" + YearMonth.now(clock.withZone(zone));

        if (mongoTemplate != null) {
            releaseMongo(dailyId, amount);
            releaseMongo(monthlyId, amount);
            return;
        }

        Object lock = inMemoryLocks.computeIfAbsent(playerId, k -> new Object());
        synchronized (lock) {
            inMemoryUsage.computeIfPresent(dailyId, (k, v) -> Math.max(0L, v - amount));
            inMemoryUsage.computeIfPresent(monthlyId, (k, v) -> Math.max(0L, v - amount));
        }
    }

    private void reserveMongo(String docId, String playerId, String type, String key, long amount, long limit) {
        if (amount > limit) {
            throw limitExceeded(type + " buy-in limit exceeded (" + properties.getTimeZone() + ").");
        }
        mongoTemplate.upsert(
                Query.query(Criteria.where("_id").is(docId)),
                new Update()
                        .setOnInsert("playerId", playerId)
                        .setOnInsert("periodType", type)
                        .setOnInsert("periodKey", key)
                        .setOnInsert("usedAmount", 0L),
                BuyInLimitUsage.class
        );
        BuyInLimitUsage updated = mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(docId).and("usedAmount").lte(limit - amount)),
                new Update().inc("usedAmount", amount),
                FindAndModifyOptions.options().returnNew(true),
                BuyInLimitUsage.class
        );
        if (updated == null) {
            throw limitExceeded(type + " buy-in limit exceeded (" + properties.getTimeZone() + ").");
        }
    }

    private void releaseMongo(String docId, long amount) {
        mongoTemplate.findAndModify(
                Query.query(Criteria.where("_id").is(docId).and("usedAmount").gte(amount)),
                new Update().inc("usedAmount", -amount),
                BuyInLimitUsage.class
        );
    }

    private static ApiException limitExceeded(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "BUY_IN_LIMIT_EXCEEDED", message);
    }
}
