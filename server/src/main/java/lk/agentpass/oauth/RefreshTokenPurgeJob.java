package lk.agentpass.oauth;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes refresh token rows that can never be used again, so the table does not grow for ever.
 *
 * <p>A row is deleted once its family's absolute lifetime ({@code agentpass.refresh-token-ttl}) has ended plus
 * {@link #KEEP_AFTER_EXPIRY}. Every row of a family carries the family's end ({@link RefreshToken#next}), so the
 * whole family goes together. Nothing is lost: an expired refresh token is already refused with the same
 * {@code invalid_grant} answer an unknown one gets, and the access tokens recorded on these rows expired long ago.
 * The audit log keeps the history (it has no foreign keys to this table).
 *
 * <p>Runs once a day ({@code agentpass.refresh-token-purge-cron}, default 03:45 server time; {@code "-"} turns it
 * off). In batches of {@link #BATCH} rows, each its own short statement, so it never holds many locks. Safe with
 * several instances: rows another instance is deleting are skipped ({@code SKIP LOCKED}), not waited for.
 */
@Component
public class RefreshTokenPurgeJob {

    static final Duration KEEP_AFTER_EXPIRY = Duration.ofDays(1);
    static final int BATCH = 1000;
    /** At most this many batches per run; the rest waits for the next run. */
    static final int MAX_BATCHES = 1000;

    private static final Logger LOG = LoggerFactory.getLogger(RefreshTokenPurgeJob.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public RefreshTokenPurgeJob(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Scheduled(cron = "${agentpass.refresh-token-purge-cron:0 45 3 * * *}")
    void daily() {
        int deleted = purgeExpired();
        if (deleted > 0) {
            LOG.info("Deleted {} expired refresh token rows", deleted);
        }
    }

    /** @return how many rows were deleted */
    int purgeExpired() {
        Instant cutoff = clock.instant().minus(KEEP_AFTER_EXPIRY);
        int total = 0;
        for (int batch = 0; batch < MAX_BATCHES; batch++) {
            int deleted = jdbc.update("""
                    DELETE FROM refresh_tokens WHERE id IN (
                        SELECT id FROM refresh_tokens WHERE expires_at < ? LIMIT ? FOR UPDATE SKIP LOCKED)""",
                    Timestamp.from(cutoff), BATCH);
            total += deleted;
            if (deleted < BATCH) {
                break;
            }
        }
        return total;
    }
}
