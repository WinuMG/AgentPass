package lk.agentpass.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lk.agentpass.agents.AgentRules.Registration;
import lk.agentpass.agents.AgentService;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.User;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The steps every delegation test needs: register MediBot, let a user allow it, and get the two tokens Token
 * Exchange takes (the user's own MediBot token and MediBot's token for itself).
 */
public final class AgentFixture {

    public static final String CALLBACK = "http://localhost:3000/callback";
    public static final String RESOURCE = "https://mcp.medibot.local";
    public static final List<String> ALLOWED = List.of("openid", "doctors:read", "appointments:book",
            "medicine:order", "payments:write");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MockMvc mvc;
    private final AgentService agents;

    public AgentFixture(MockMvc mvc, AgentService agents) {
        this.mvc = mvc;
        this.agents = agents;
    }

    /** MediBot: payments:write is risky; it may get tokens for {@link #RESOURCE} only. */
    public Registered registerMediBot(User owner) {
        return agents.register(owner, new Registration("MediBot", owner.getId().toString(), ALLOWED,
                List.of("payments:write"), List.of(CALLBACK), Instant.now().plus(Duration.ofDays(30)).toString(),
                List.of(RESOURCE)), "127.0.0.1");
    }

    public static MockHttpSession loggedIn(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now().truncatedTo(ChronoUnit.SECONDS));
        return session;
    }

    /** The user logs in through the agent and allows {@code scope} (the consent page if needed); their token. */
    public String subjectToken(MockHttpSession session, Registered agent, String scope, String duration)
            throws Exception {
        String verifier = verifier();
        String location = mvc.perform(get("/authorize").session(session)
                        .queryParam("response_type", "code")
                        .queryParam("client_id", agent.agent().clientId())
                        .queryParam("redirect_uri", CALLBACK)
                        .queryParam("scope", scope)
                        .queryParam("state", "st")
                        .queryParam("nonce", "n-1")
                        .queryParam("code_challenge", challenge(verifier))
                        .queryParam("code_challenge_method", "S256"))
                .andExpect(status().isFound())
                .andReturn().getResponse().getHeader(HttpHeaders.LOCATION);
        if ("/consent".equals(location)) {
            String requestId = JsonPath.read(mvc.perform(get("/api/consent").session(session))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.requestId");
            location = JsonPath.read(mvc.perform(post("/api/consent").session(session).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"requestId\":\"" + requestId + "\",\"decision\":\"allow\",\"duration\":\""
                                    + duration + "\"}"))
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.redirect");
        }
        String code = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
        assertThat(code).as(location).isNotBlank();
        return JsonPath.read(mvc.perform(post("/token").with(httpBasic(agent.agent().clientId(), agent.clientSecret()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "authorization_code")
                        .formField("code", code)
                        .formField("redirect_uri", CALLBACK)
                        .formField("code_verifier", verifier))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.access_token");
    }

    /** The agent's own token (client credentials): the actor. */
    public String actorToken(Registered agent) throws Exception {
        return JsonPath.read(mvc.perform(post("/token").with(httpBasic(agent.agent().clientId(), agent.clientSecret()))
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .formField("grant_type", "client_credentials"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.access_token");
    }

    /** The fields of a correct exchange; tests change or remove one. */
    public static Map<String, String> fields(String subject, String actor) {
        return new LinkedHashMap<>(Map.of(
                "subject_token", subject,
                "subject_token_type", TokenExchangeHandler.ACCESS_TOKEN_TYPE,
                "actor_token", actor,
                "actor_token_type", TokenExchangeHandler.ACCESS_TOKEN_TYPE,
                "resource", RESOURCE));
    }

    public ResultActions exchange(Registered agent, Map<String, String> fields) throws Exception {
        MockHttpServletRequestBuilder request = post("/token")
                .with(httpBasic(agent.agent().clientId(), agent.clientSecret()))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
        fields.forEach(request::formField);
        return mvc.perform(request);
    }

    /** Exchanges and returns the new token. */
    public String delegatedToken(Registered agent, String subject, String scope) throws Exception {
        Map<String, String> form = fields(subject, actorToken(agent));
        if (scope != null) {
            form.put("scope", scope);
        }
        return JsonPath.read(exchange(agent, form).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(), "$.access_token");
    }

    public ResultActions introspect(String token, String api, String secret) throws Exception {
        return mvc.perform(post("/introspect").with(httpBasic(api, secret))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .formField("token", token));
    }

    private static String verifier() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String challenge(String verifier) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    }
}
