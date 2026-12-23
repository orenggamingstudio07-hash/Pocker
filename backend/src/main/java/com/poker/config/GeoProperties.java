package com.poker.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashSet;
import java.util.Set;

@ConfigurationProperties(prefix = "app.geo")
public class GeoProperties {

    private boolean enabled = true;
    private boolean realMoneyEnabled = false;
    private Set<String> blockedCountries = new LinkedHashSet<>(Set.of("IN"));
    private Set<String> trustedProxies = new LinkedHashSet<>();
    private boolean blockUnknownOnRealMoney = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isRealMoneyEnabled() {
        return realMoneyEnabled;
    }

    public void setRealMoneyEnabled(boolean realMoneyEnabled) {
        this.realMoneyEnabled = realMoneyEnabled;
    }

    public Set<String> getBlockedCountries() {
        return blockedCountries;
    }

    public void setBlockedCountries(Set<String> blockedCountries) {
        this.blockedCountries = blockedCountries == null ? new LinkedHashSet<>() : new LinkedHashSet<>(blockedCountries);
    }

    public Set<String> getTrustedProxies() {
        return trustedProxies;
    }

    public void setTrustedProxies(Set<String> trustedProxies) {
        this.trustedProxies = trustedProxies == null ? new LinkedHashSet<>() : new LinkedHashSet<>(trustedProxies);
    }

    public boolean isBlockUnknownOnRealMoney() {
        return blockUnknownOnRealMoney;
    }

    public void setBlockUnknownOnRealMoney(boolean blockUnknownOnRealMoney) {
        this.blockUnknownOnRealMoney = blockUnknownOnRealMoney;
    }
}
