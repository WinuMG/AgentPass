package lk.agentpass.authn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Sign-up API against real PostgreSQL (FR-01).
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
    void storesAnArgon2idHashNeverThePassword() throws Exception {
        String email = uniqueEmail();

        signup(email, PASSWORD, PASSWORD)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(email));

        User user = users.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(user.getPasswordHash()).startsWith("$argon2id$").doesNotContain(PASSWORD);
        assertThat(user.isEmailVerified()).isFalse();
        assertThat(user.getCreatedAt()).isNotNull();
    }

    @Test
    void normalisesTheEmail() throws Exception {
        String local = "kasun-" + UUID.randomUUID();

        signup("  " + local.toUpperCase() + "@Example.COM ", PASSWORD, PASSWORD)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(local + "@example.com"));

        assertThat(rowsWithEmail(local + "@example.com")).isEqualTo(1);
    }

    @Test
    void refusesAnEmailThatIsAlreadyRegisteredInAnyLetterCase() throws Exception {
        String email = uniqueEmail();
        signup(email, PASSWORD, PASSWORD).andExpect(status().isCreated());

        signup(email.toUpperCase(), PASSWORD, PASSWORD)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("email_taken"))
                .andExpect(jsonPath("$.detail").value("This email is already registered"));

        assertThat(rowsWithEmail(email)).isEqualTo(1);
    }

    @Test
    void refusesAPasswordShorterThan12Characters() throws Exception {
        String email = uniqueEmail();

        signup(email, "elevenchars", "elevenchars")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors.password").value("Password must be 12 to 128 characters long"));

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesAPasswordLongerThan128Characters() throws Exception {
        String email = uniqueEmail();
        String tooLong = "x".repeat(129);

        signup(email, tooLong, tooLong)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.password").exists());

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesPasswordsThatDoNotMatch() throws Exception {
        String email = uniqueEmail();

        signup(email, PASSWORD, PASSWORD + "!")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.confirmPassword").value("Passwords do not match"));

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesAnInvalidEmail() throws Exception {
        signup("not-an-email", PASSWORD, PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.email").value("Enter a valid email address"));

        assertThat(rowsWithEmail("not-an-email")).isZero();
    }

    @Test
    void answersInProblemDetailsFormat() throws Exception {
        signup("not-an-email", PASSWORD, PASSWORD)
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void neverEchoesThePassword() throws Exception {
        signup(uniqueEmail(), PASSWORD, PASSWORD + "!")
                .andExpect(content().string(not(containsString(PASSWORD))));
    }

    @Test
    void requiresTheCsrfToken() throws Exception {
        String email = uniqueEmail();

        mvc.perform(post("/api/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(email, PASSWORD, PASSWORD)))
                .andExpect(status().isForbidden());

        assertThat(rowsWithEmail(email)).isZero();
    }

    @Test
    void refusesFormPostsSoOtherSitesCannotSubmitIt() throws Exception {
        mvc.perform(post("/api/auth/signup")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("email", uniqueEmail())
                        .param("password", PASSWORD)
                        .param("confirmPassword", PASSWORD))
                .andExpect(status().isUnsupportedMediaType());
    }

    private ResultActions signup(String email, String password, String confirmPassword) throws Exception {
        return mvc.perform(post("/api/auth/signup")
                .with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json(email, password, confirmPassword)));
    }

    private static String json(String email, String password, String confirmPassword) {
        return """
                {"email": "%s", "password": "%s", "confirmPassword": "%s"}"""
                .formatted(email, password, confirmPassword);
    }

    private int rowsWithEmail(String email) {
        Integer rows = jdbc.queryForObject(
                "select count(*) from users where lower(email) = lower(?)", Integer.class, email.trim());
        return rows == null ? 0 : rows;
    }

    private static String uniqueEmail() {
        return "user-" + UUID.randomUUID() + "@example.com";
    }
}
