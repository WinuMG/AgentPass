package lk.agentpass;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * AgentPass identity server entry point.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class AgentPassApplication {

    public static void main(String[] args) {
        SpringApplication.run(AgentPassApplication.class, args);
    }
}
