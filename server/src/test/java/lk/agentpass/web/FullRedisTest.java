package lk.agentpass.web;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** A real Redis with no memory left: nothing is allowed, and callers are told to try again later (FA-38). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class FullRedisTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private StringRedisTemplate redis;

    /** Not a start option: Redis refuses SUBSCRIBE too when it is full, and AgentPass then does not start. */
    @BeforeEach
    void fillRedis() {
        limitRedisTo("0");
        redis.opsForValue().set("filler", "x".repeat(1_100_000));
        limitRedisTo("1mb");
    }

    /** Other tests use this Redis too. */
    @AfterEach
    void giveItsMemoryBack() {
        limitRedisTo("0");
        redis.delete("filler");
    }

    @Test
    void aLoginIsRefusedWithTryAgainLaterAndWorksAgainOnceThereIsMemory() throws Exception {
        login().andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(jsonPath("$.code").value("temporarily_unavailable"));

        limitRedisTo("0");
        login().andExpect(status().isUnauthorized());
    }

    @Test
    void anApiCheckingATokenIsToldToTryAgainLater() throws Exception {
        mvc.perform(post("/introspect").with(httpBasic("no-such-app", "wrong")).param("token", "x")
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "5"))
                .andExpect(jsonPath("$.error").value("temporarily_unavailable"));
    }

    @Test
    void whatNeedsNoRedisStillWorks() throws Exception {
        mvc.perform(get("/jwks.json")).andExpect(status().isOk());
    }

    private ResultActions login() throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\": \"someone@example.com\", \"password\": \"wrong horse battery\"}"));
    }

    private void limitRedisTo(String maxMemory) {
        redis.execute((RedisCallback<Void>) connection -> {
            connection.serverCommands().setConfig("maxmemory", maxMemory);
            return null;
        });
    }
}
