package lk.agentpass;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;

/**
 * Boots the full application against real PostgreSQL and Redis containers.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.MOCK)
@AutoConfigureMockMvc
class AgentPassApplicationTests {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void flywayCreatesTheSchema() {
        Integer tables = jdbc.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'public' and table_name in "
                        + "('users','passkeys','totp_secrets','clients','agents','consents',"
                        + "'refresh_tokens','signing_keys','audit_events')",
                Integer.class);
        assertThat(tables).isEqualTo(9);
    }

    @Test
    void auditLogIsAppendOnly() {
        jdbc.update("insert into audit_events (event_type, result) values ('test.event', 'success')");
        assertThatThrownBy(
                () -> jdbc.update("delete from audit_events"))
                .hasMessageContaining("append-only");
    }

    @Test
    void healthEndpointIsPublic() throws Exception {
        mvc.perform(MockMvcRequestBuilders.get("/actuator/health"))
                .andExpect(MockMvcResultMatchers.status().isOk());
    }

    @Test
    void unknownEndpointsAreDeniedByDefault() throws Exception {
        mvc.perform(MockMvcRequestBuilders.get("/internal/not-an-endpoint"))
                .andExpect(MockMvcResultMatchers.status().isForbidden());
    }
}
