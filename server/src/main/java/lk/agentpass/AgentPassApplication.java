package lk.agentpass;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration;

/**
 * AgentPass identity server entry point.
 *
 * <p>{@link UserDetailsServiceAutoConfiguration} is excluded: it would create a default in-memory user with a
 * generated password. AgentPass authenticates users itself (package {@code authn}).
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class AgentPassApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentPassApplication.class, args);
    }
}
