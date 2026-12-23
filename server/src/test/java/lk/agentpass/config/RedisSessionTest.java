package lk.agentpass.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import lk.agentpass.AgentPassApplication;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SignupService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Browser sessions as production keeps them: in Redis (Spring Session), over real HTTP with real cookies. Most other
 * tests use MockMvc's in-memory sessions (see src/test/resources/application.properties); this one turns the Redis
 * store back on.
 *
 * <p>A second AgentPass instance is started on the same database and Redis, as a second Kubernetes pod would be. One
 * cookie jar talks to both (cookies ignore the port), as a browser behind a load balancer does.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "spring.autoconfigure.exclude=")
class RedisSessionTest {

    private static final String PASSWORD = "correct horse battery";
    private static final Pattern SECRET_IN_URI = Pattern.compile("secret=([A-Z2-7]+)");

    private static ConfigurableApplicationContext secondInstance;

    @LocalServerPort
    private int port;

    @Autowired
    private SignupService signupService;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private LettuceConnectionFactory redisConnections;

    private String email;
    private Browser browser;

    @BeforeEach
    void setUp() {
        email = "session-" + UUID.randomUUID() + "@example.com";
        signupService.signup(email, PASSWORD);
        browser = new Browser();
    }

    @AfterAll
    static void stopSecondInstance() {
        if (secondInstance != null) {
            secondInstance.close();
        }
    }

    @Test
    void aLoginIsKeptInRedisAndTheCookieKeepsItsRules() throws Exception {
        HttpResponse<String> login = browser.login(first(), email, PASSWORD);

        assertThat(login.statusCode()).isEqualTo(200);
        String cookie = login.headers().allValues("Set-Cookie").stream()
                .filter(header -> header.startsWith("AGENTPASS_SESSION=")).findFirst().orElseThrow();
        assertThat(cookie).contains("Path=/").containsIgnoringCase("HttpOnly").contains("SameSite=Lax")
                .as("plain http here: Secure only with COOKIE_SECURE=true or over https")
                .doesNotContainIgnoringCase("Secure");
        assertThat(redis.keys("agentpass:session:sessions:*")).isNotEmpty();
        assertThat(browser.get(first(), "/api/account").statusCode()).isEqualTo(200);
    }

    @Test
    void aLoginOnOneServerCopyWorksOnTheOther() throws Exception {
        String second = secondInstanceUrl();
        assertThat(browser.login(first(), email, PASSWORD).statusCode()).isEqualTo(200);

        HttpResponse<String> account = browser.get(second, "/api/account");

        assertThat(account.statusCode()).isEqualTo(200);
        assertThat(account.body()).contains(email);
    }

    @Test
    void aLogoutOnOneServerCopyEndsTheSessionOnTheOther() throws Exception {
        String second = secondInstanceUrl();
        browser.login(first(), email, PASSWORD);

        assertThat(browser.post(second, "/api/auth/logout", "").statusCode()).isEqualTo(204);

        assertThat(browser.get(first(), "/api/account").statusCode()).isEqualTo(401);
    }

    @Test
    void aLoginReplacesTheSessionIdSoAPlantedIdIsUseless() throws Exception {
        browser.login(first(), email, PASSWORD);
        String before = browser.sessionId();

        browser.login(first(), email, PASSWORD);

        assertThat(browser.sessionId()).isNotEqualTo(before);
        Browser attacker = new Browser();
        attacker.setSessionId(before);
        assertThat(attacker.get(first(), "/api/account").statusCode()).isEqualTo(401);
    }

    @Test
    void aTwoStepSetupInProgressNeverPutsThePlainSecretIntoRedis() throws Exception {
        browser.login(first(), email, PASSWORD);

        HttpResponse<String> start = browser.post(first(), "/api/account/totp/start", "");

        assertThat(start.statusCode()).isEqualTo(200);
        Matcher secret = SECRET_IN_URI.matcher(start.body());
        assertThat(secret.find()).isTrue();
        byte[] plain = secret.group(1).getBytes(StandardCharsets.US_ASCII);
        try (RedisConnection connection = redisConnections.getConnection()) {
            Set<byte[]> keys = connection.keyCommands().keys(
                    "agentpass:session:sessions:*".getBytes(StandardCharsets.UTF_8));
            assertThat(keys).isNotEmpty();
            for (byte[] key : keys) {
                Map<byte[], byte[]> fields = connection.hashCommands().hGetAll(key);
                for (byte[] value : fields.values()) {
                    assertThat(indexOf(value, plain)).as("plain TOTP secret in the stored session").isEqualTo(-1);
                }
            }
        }
        // The setup still works from the encrypted copy: the QR code is served.
        assertThat(browser.get(first(), "/api/account/totp/qr").statusCode()).isEqualTo(200);
    }

    private String first() {
        return "http://localhost:" + port;
    }

    /** A second AgentPass on the same database and Redis, started once for the tests that need it. */
    private synchronized String secondInstanceUrl() throws SQLException {
        if (secondInstance == null) {
            HikariDataSource db = dataSource.unwrap(HikariDataSource.class);
            secondInstance = new SpringApplicationBuilder(AgentPassApplication.class)
                    // Like a real pod: none of the test-only configuration (containers, movable clock) is picked up.
                    .initializers(context -> context.getBeanFactory()
                            .registerSingleton("mainClassesOnly", new MainClassesOnly()))
                    .run(
                    "--server.port=0",
                    "--management.server.port=",
                    "--spring.autoconfigure.exclude=",
                    "--spring.datasource.url=" + db.getJdbcUrl(),
                    "--spring.datasource.username=" + db.getUsername(),
                    "--spring.datasource.password=" + db.getPassword(),
                    "--spring.data.redis.host=" + redisConnections.getHostName(),
                    "--spring.data.redis.port=" + redisConnections.getPort());
        }
        return "http://localhost:" + secondInstance.getEnvironment().getProperty("local.server.port");
    }

    /** Leaves out every class compiled from src/test when the second instance scans for components. */
    private static final class MainClassesOnly extends TypeExcludeFilter {

        @Override
        public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
            return reader.getResource().getURL().toString().contains("/test-classes/");
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof MainClassesOnly;
        }

        @Override
        public int hashCode() {
            return MainClassesOnly.class.hashCode();
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** A browser: one cookie jar for every port of localhost, the CSRF header taken from the XSRF-TOKEN cookie. */
    private static final class Browser {

        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> login(String base, String email, String password) throws IOException,
                InterruptedException {
            get(base, "/api/auth/csrf");
            return post(base, "/api/auth/login",
                    "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        }

        HttpResponse<String> get(String base, String path) throws IOException, InterruptedException {
            return http.send(HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String base, String path, String json) throws IOException, InterruptedException {
            if (cookie("XSRF-TOKEN") == null) {
                get(base, "/api/auth/csrf");
            }
            return http.send(HttpRequest.newBuilder(URI.create(base + path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"))
                            .POST(HttpRequest.BodyPublishers.ofString(json))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String sessionId() {
            return cookie("AGENTPASS_SESSION");
        }

        void setSessionId(String value) {
            HttpCookie cookie = new HttpCookie("AGENTPASS_SESSION", value);
            cookie.setPath("/");
            cookie.setVersion(0);
            cookies.getCookieStore().add(URI.create("http://localhost/"), cookie);
        }

        private String cookie(String name) {
            List<HttpCookie> all = cookies.getCookieStore().getCookies();
            return all.stream().filter(c -> c.getName().equals(name)).map(HttpCookie::getValue).findFirst()
                    .orElse(null);
        }
    }
}
