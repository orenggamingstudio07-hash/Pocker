package com.poker.wallet;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

@Document(collection = "buy_in_limit_usages")
public class BuyInLimitUsage {

    @Id
    private String id;
    private String playerId;
    private String periodType;
    private String periodKey;
    private long usedAmount;

    protected BuyInLimitUsage() {
    }

    public BuyInLimitUsage(String id, String playerId, String periodType, String periodKey, long usedAmount) {
        this.id = id;
        this.playerId = playerId;
        this.periodType = periodType;
        this.periodKey = periodKey;
        this.usedAmount = usedAmount;
    }

    public String getId() {
        return id;
    }

    public String getPlayerId() {
        return playerId;
    }

    public String getPeriodType() {
        return periodType;
    }

    public String getPeriodKey() {
        return periodKey;
    }

    public long getUsedAmount() {
        return usedAmount;
    }
}
