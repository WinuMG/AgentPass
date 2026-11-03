package lk.agentpass;

import org.springframework.boot.SpringApplication;

/**
 * Runs AgentPass locally with throwaway Testcontainers instead of Docker Compose.
 * Start it with {@code ./mvnw spring-boot:test-run}.
 */
public final class TestAgentPassApplication {

    private TestAgentPassApplication() {
    }

    public static void main(String[] args) {
        SpringApplication.from(AgentPassApplication::main).with(TestcontainersConfiguration.class).run(args);
    }
}
