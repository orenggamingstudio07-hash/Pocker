package com.poker.wallet;

import com.poker.config.BuyInLimitProperties;
import com.poker.config.GeoProperties;
import com.poker.exception.ApiException;
import com.poker.operations.OperatorSessionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;

@Service
public class BuyInLimitService {

    public record BuyInReservation(String dailyId, String monthlyId, long amount) {
    }

    private final BuyInLimitProperties properties;
    private final MongoTemplate mongoTemplate;
    private final Clock clock;
    @Autowired(required = false)
    private GeoProperties geoProperties;
    @Autowired(required = false)
    private OperatorSessionRepository operatorSessions;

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

    public BuyInReservation reserveBuyIn(String playerId, long amount) {
        if (playerId == null || playerId.isBlank() || amount <= 0) {
            return null;
        }
        if (mongoTemplate == null) {
            throw limitUnavailable("Buy-in limit verification is unavailable.");
        }
        ZoneId zone = zoneId();
        Instant now = clock.instant();
        String dailyKey = LocalDate.ofInstant(now, zone).toString();
        String monthlyKey = YearMonth.from(now.atZone(zone)).toString();
        String dailyId = playerId + ":DAILY:" + dailyKey;
        String monthlyId = playerId + ":MONTHLY:" + monthlyKey;

        reserveMongo(dailyId, playerId, "DAILY", dailyKey, amount, properties.getDailyLimit());
        try {
            reserveMongo(monthlyId, playerId, "MONTHLY", monthlyKey, amount, properties.getMonthlyLimit());
        } catch (RuntimeException ex) {
            safeReleaseMongo(dailyId, amount);
            throw ex;
        }
        return new BuyInReservation(dailyId, monthlyId, amount);
    }

    public void releaseBuyIn(BuyInReservation reservation) {
        if (reservation == null || mongoTemplate == null || reservation.amount() <= 0) {
            return;
        }
        safeReleaseMongo(reservation.dailyId(), reservation.amount());
        safeReleaseMongo(reservation.monthlyId(), reservation.amount());
    }

    public void releaseBuyIn(String playerId, long amount) {
        releaseBuyIn(playerId, amount, clock.instant());
    }

    public void releaseBuyIn(String playerId, long amount, Instant reservedAt) {
        if (playerId == null || playerId.isBlank() || amount <= 0 || mongoTemplate == null) {
            return;
        }
        Instant effective = reservedAt == null ? clock.instant() : reservedAt;
        ZoneId zone = zoneId();
        String dailyId = playerId + ":DAILY:" + LocalDate.ofInstant(effective, zone);
        String monthlyId = playerId + ":MONTHLY:" + YearMonth.from(effective.atZone(zone));
        safeReleaseMongo(dailyId, amount);
        safeReleaseMongo(monthlyId, amount);
    }

    private void reserveMongo(String docId, String playerId, String type, String key, long amount, long limit) {
        if (amount > limit) {
            throw limitExceeded(type + " buy-in limit exceeded (" + properties.getTimeZone() + ").");
        }
        final BuyInLimitUsage updated;
        try {
            mongoTemplate.upsert(
                    Query.query(Criteria.where("_id").is(docId)),
                    new Update()
                            .setOnInsert("playerId", playerId)
                            .setOnInsert("periodType", type)
                            .setOnInsert("periodKey", key)
                            .setOnInsert("usedAmount", 0L),
                    BuyInLimitUsage.class
            );
            updated = mongoTemplate.findAndModify(
                    Query.query(Criteria.where("_id").is(docId).and("usedAmount").lte(limit - amount)),
                    new Update().inc("usedAmount", amount),
                    FindAndModifyOptions.options().returnNew(true),
                    BuyInLimitUsage.class
            );
        } catch (ApiException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw limitUnavailable("Unable to verify buy-in limits.");
        }
        if (updated == null) {
            throw limitExceeded(type + " buy-in limit exceeded (" + properties.getTimeZone() + ").");
        }
    }

    private void safeReleaseMongo(String docId, long amount) {
        try {
            mongoTemplate.findAndModify(
                    Query.query(Criteria.where("_id").is(docId).and("usedAmount").gte(amount)),
                    new Update().inc("usedAmount", -amount),
                    BuyInLimitUsage.class
            );
        } catch (RuntimeException ignored) {
        }
    }

    private static ApiException limitExceeded(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "BUY_IN_LIMIT_EXCEEDED", message);
    }

    private static ApiException limitUnavailable(String message) {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BUY_IN_LIMIT_UNAVAILABLE", message);
    }

    @EventListener(ApplicationReadyEvent.class)
    public void purgeNonRealMoneyUsage() {
        if (mongoTemplate == null) {
            return;
        }
        if (geoProperties != null && !geoProperties.isRealMoneyEnabled()) {
            mongoTemplate.remove(new Query(), BuyInLimitUsage.class);
            return;
        }
        if (operatorSessions != null) {
            var usages = mongoTemplate.findAll(BuyInLimitUsage.class);
            for (BuyInLimitUsage usage : usages) {
                if (usage.getPlayerId() != null
                        && operatorSessions.findByPlayerId(usage.getPlayerId()).isEmpty()) {
                    mongoTemplate.remove(Query.query(Criteria.where("_id").is(usage.getId())), BuyInLimitUsage.class);
                }
            }
        }
    }
}
