package lk.agentpass;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Gives the whole application a {@link MutableClock}, for tests where time must pass (key rotation). It starts at the
 * real time, so rows the database stamps with {@code now()} line up with it; tests only ever move it forward.
 *
 * <p>Importing it makes a separate Spring context with its own containers, so moving time never affects other tests.
 */
@TestConfiguration(proxyBeanMethods = false)
public class MovableClockConfig {

    @Bean
    @Primary
    MutableClock movableClock() {
        return new MutableClock(Instant.now().truncatedTo(ChronoUnit.SECONDS));
    }
}
