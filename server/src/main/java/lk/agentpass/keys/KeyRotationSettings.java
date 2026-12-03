package lk.agentpass.keys;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Key rotation settings, {@code agentpass.keys.*} in {@code application.yml} (FR-17). The daily job's time is
 * {@code agentpass.keys.rotation-cron}, read by {@link KeyRotationJob}.
 *
 * @param rotationPeriod   how long a key signs before the job publishes a next key (30 days)
 * @param nextKeyMinAge    how long a next key is published before the job promotes it (1 day)
 * @param minPublishTime   the shortest time a next key must be published before an admin may promote it without
 *                         {@code force}: longer than the 5-minute cache on {@code /jwks.json}
 * @param retiredKeyMargin how much longer than the longest token lifetime a retired key stays published
 */
@Validated
@ConfigurationProperties(prefix = "agentpass.keys")
public record KeyRotationSettings(
        @DefaultValue("30d") Duration rotationPeriod,
        @DefaultValue("1d") Duration nextKeyMinAge,
        @DefaultValue("10m") Duration minPublishTime,
        @DefaultValue("1h") Duration retiredKeyMargin) {

    /** Must stay above the {@code max-age} of {@code /jwks.json} ({@link JwksController}). */
    static final Duration JWKS_CACHE_TIME = Duration.ofMinutes(5);

    public KeyRotationSettings {
        if (minPublishTime.compareTo(JWKS_CACHE_TIME) <= 0) {
            throw new IllegalArgumentException("agentpass.keys.min-publish-time must be longer than "
                    + JWKS_CACHE_TIME + ", the cache time of /jwks.json");
        }
        if (nextKeyMinAge.compareTo(minPublishTime) < 0) {
            throw new IllegalArgumentException("agentpass.keys.next-key-min-age must be at least min-publish-time");
        }
        if (rotationPeriod.isNegative() || rotationPeriod.isZero() || retiredKeyMargin.isNegative()) {
            throw new IllegalArgumentException("agentpass.keys.rotation-period must be positive and "
                    + "retired-key-margin not negative");
        }
    }
}
