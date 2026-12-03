package lk.agentpass.keys;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Rotates the signing keys by itself (FR-17).
 *
 * <ul>
 *   <li>Once a day ({@code agentpass.keys.rotation-cron}, default 03:15 server time): {@link
 *       KeyRotationService#runSchedule()}. {@code "-"} turns it off (the tests do).</li>
 *   <li>Every minute: sign with the key the database says is active, so every instance follows a promote made on
 *       another one.</li>
 * </ul>
 * Safe with several instances: each runs the daily job, but the database lets only the first one make the next key
 * or promote it; the others find nothing left to do.
 */
@Component
public class KeyRotationJob {

    private final KeyRotationService rotation;
    private final KeyService keys;

    public KeyRotationJob(KeyRotationService rotation, KeyService keys) {
        this.rotation = rotation;
        this.keys = keys;
    }

    @Scheduled(cron = "${agentpass.keys.rotation-cron:0 15 3 * * *}")
    void daily() {
        rotation.runSchedule();
    }

    @Scheduled(fixedDelayString = "${agentpass.keys.refresh-interval:PT1M}",
            initialDelayString = "${agentpass.keys.refresh-interval:PT1M}")
    void followActiveKey() {
        keys.refreshActive();
    }
}
