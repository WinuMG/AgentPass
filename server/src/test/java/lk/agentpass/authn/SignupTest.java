package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Sign-up against real PostgreSQL (FR-01).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class SignupTest {

    private static final String PASSWORD = "correct horse battery";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private UserRepository users;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void showsTheFormWithACsrfField() throws Exception {
        mvc.perform(get("/signup"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    void storesAnArgon2idHashNeverThePassword() throws Exception {
        String email = uniqueEmail();

        signup(email, PASSWORD, PASSWORD)
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/login?registered"));

        User user = users.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(user.getPasswordHash()).startsWith("$argon2id$").doesNotContain(PASSWORD);
        assertThat(user.isEmailVerified()).isFalse();
        assertThat(user.getCreatedAt()).isNotNull();
    }

    @Test
    void normalisesTheEmail() throws Exception {
        String local = "kasun-" + UUID.randomUUID();

        signup("  " + local.toUpperCase() + "@Example.COM ", PASSWORD, PASSWORD)
                .andExpect(redirectedUrl("/login?registered"));

        assertThat(rowsWithEmail(local + "@example.com")).isEqualTo(1);
        assertThat(users.findByEmailIgnoreCase(local + "@example.com").orElseThrow().getEmail())
                .isEqualTo(local + "@example.com");
    }

    @Test
    void refusesAnEmailThatIsAlreadyRegisteredInAnyLetterCase() throws Exception {
        String email = uniqueEmail();
        signup(email, PASSWORD, PASSWORD).andExpect(redirectedUrl("/login?registered"));

        signup(email.toUpperCase(), PASSWORD, PASSWORD)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("This email is already registered")));

        assertThat(rowsWithEmail(email)).isEqualTo(1);
    }

    @Test
    void refusesAPasswordShorterThan12Characters() throws Exception {
        String email = uniqueEmail();

        signup(email, "elevenchars", "elevenchars")
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Password must be 12 to 128 characters long")));

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesAPasswordLongerThan128Characters() throws Exception {
        String email = uniqueEmail();
        String tooLong = "x".repeat(129);

        signup(email, tooLong, tooLong).andExpect(status().isOk());

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesPasswordsThatDoNotMatch() throws Exception {
        String email = uniqueEmail();

        signup(email, PASSWORD, PASSWORD + "!")
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Passwords do not match")));

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesAnInvalidEmail() throws Exception {
        signup("not-an-email", PASSWORD, PASSWORD)
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Enter a valid email address")));

        assertThat(rowsWithEmail("not-an-email")).isZero();
    }

    @Test
    void neverEchoesThePasswordBackToThePage() throws Exception {
        signup(uniqueEmail(), PASSWORD, PASSWORD + "!")
                .andExpect(content().string(not(containsString(PASSWORD))));
    }

    @Test
    void requiresTheCsrfToken() throws Exception {
        String email = uniqueEmail();

        mvc.perform(post("/signup")
                        .param("email", email)
                        .param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isForbidden());

        assertThat(rowsWithEmail(email)).isZero();
    }

    private ResultActions signup(String email, String password, String confirmPassword) throws Exception {
        return mvc.perform(post("/signup")
                .with(csrf())
                .param("email", email)
                .param("password", password)
                .param("confirmPassword", confirmPassword));
    }

    private int rowsWithEmail(String email) {
        Integer rows = jdbc.queryForObject(
                "select count(*) from users where lower(email) = lower(?)", Integer.class, email);
        return rows == null ? 0 : rows;
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }
}
