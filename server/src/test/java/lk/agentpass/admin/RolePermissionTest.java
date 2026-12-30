package lk.agentpass.admin;

import static java.util.stream.Collectors.toSet;
import static lk.agentpass.roles.Role.ADMIN;
import static lk.agentpass.roles.Role.AUDITOR;
import static lk.agentpass.roles.Role.DEVELOPER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import lk.agentpass.TestRoles;
import lk.agentpass.TestcontainersConfiguration;
import lk.agentpass.authn.SessionKeys;
import lk.agentpass.authn.SignupService;
import lk.agentpass.authn.User;
import lk.agentpass.roles.Role;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Console roles (ADR 0006): every role against every admin endpoint, own agents only for a developer, and an
 * administrator who is always left.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class RolePermissionTest {

    private static final String PASSWORD = "correct horse battery";
    private static final Set<Role> EVERYONE = Set.of(ADMIN, DEVELOPER, AUDITOR);
    private static final Set<Role> READERS = Set.of(ADMIN, AUDITOR);
    private static final Set<Role> ADMINS = Set.of(ADMIN);

    /** Written out by hand, not read from the code: a new endpoint must be added here, or the test fails. */
    private static final Map<String, Set<Role>> WHO_MAY = Map.ofEntries(
            Map.entry("GET /admin/api/me", EVERYONE),
            Map.entry("GET /admin/api/roles", READERS),
            Map.entry("GET /admin/api/users", READERS),
            Map.entry("PUT /admin/api/users/{id}/roles", ADMINS),
            Map.entry("POST /admin/api/users/{id}/disable", ADMINS),
            Map.entry("POST /admin/api/users/{id}/enable", ADMINS),
            Map.entry("DELETE /admin/api/users/{id}", ADMINS),
            Map.entry("DELETE /admin/api/users/{id}/totp", ADMINS),
            Map.entry("GET /admin/api/agents", EVERYONE),
            Map.entry("GET /admin/api/agents/{id}", EVERYONE),
            Map.entry("GET /admin/api/agents/options", Set.of(ADMIN, DEVELOPER)),
            Map.entry("POST /admin/api/agents", Set.of(ADMIN, DEVELOPER)),
            Map.entry("POST /admin/api/agents/{id}/suspend", ADMINS),
            Map.entry("POST /admin/api/agents/{id}/activate", ADMINS),
            Map.entry("POST /admin/api/agents/{id}/secret", ADMINS),
            Map.entry("PUT /admin/api/agents/{id}/limit", ADMINS),
            Map.entry("DELETE /admin/api/agents/{id}", ADMINS),
            Map.entry("GET /admin/api/policies", READERS),
            Map.entry("GET /admin/api/policies/options", READERS),
            Map.entry("GET /admin/api/policies/{id}", READERS),
            Map.entry("POST /admin/api/policies/simulate", READERS),
            Map.entry("GET /admin/api/security/summary", READERS),
            Map.entry("GET /admin/api/security/events", READERS),
            Map.entry("POST /admin/api/policies", ADMINS),
            Map.entry("PUT /admin/api/policies/{id}", ADMINS),
            Map.entry("DELETE /admin/api/policies/{id}", ADMINS),
            Map.entry("GET /admin/api/clients", READERS),
            Map.entry("GET /admin/api/clients/{id}", READERS),
            Map.entry("GET /admin/api/clients/options", READERS),
            Map.entry("POST /admin/api/clients", ADMINS),
            Map.entry("PUT /admin/api/clients/{id}", ADMINS),
            Map.entry("POST /admin/api/clients/{id}/secret", ADMINS),
            Map.entry("DELETE /admin/api/clients/{id}", ADMINS),
            Map.entry("GET /admin/api/consents", READERS),
            Map.entry("POST /admin/api/consents/{id}/revoke", ADMINS),
            Map.entry("GET /admin/api/keys", READERS),
            Map.entry("POST /admin/api/keys/rotate", ADMINS),
            Map.entry("POST /admin/api/keys/promote", ADMINS),
            Map.entry("DELETE /admin/api/keys/{kid}", ADMINS),
            Map.entry("GET /admin/api/audit", READERS),
            Map.entry("GET /admin/api/audit/options", READERS));

    @Autowired
    private MockMvc mvc;

    @Autowired
    private SignupService signupService;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AdminGuard guard;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;

    private User admin;

    @BeforeEach
    void setUp() {
        admin = newUser(ADMIN);
    }

    // Every role, every endpoint

    @Test
    void everyAdminEndpointIsOpenToExactlyTheRolesInTheTable() throws Exception {
        Map<String, HandlerMethod> endpoints = adminEndpoints();
        assertThat(endpoints.keySet()).isEqualTo(WHO_MAY.keySet());

        for (Role role : Role.values()) {
            MockHttpSession session = session(newUser(role));
            for (Map.Entry<String, HandlerMethod> endpoint : endpoints.entrySet()) {
                MockHttpServletResponse response = askGuard(session, endpoint.getValue());

                boolean may = WHO_MAY.get(endpoint.getKey()).contains(role);
                assertThat(response.getStatus()).as(role + " " + endpoint.getKey()).isEqualTo(may ? 200 : 403);
                assertThat(response.getContentAsString()).as(role + " " + endpoint.getKey())
                        .contains(may ? "" : "\"code\":\"not_allowed\"");
            }
        }
    }

    @Test
    void anEndpointThatForgotItsPermissionIsRefusedEvenForAnAdministrator() throws Exception {
        Method forgotten = getClass().getDeclaredMethod("endpointWithoutAPermission");

        assertThat(askGuard(session(admin), new HandlerMethod(this, forgotten)).getStatus()).isEqualTo(403);
    }

    void endpointWithoutAPermission() {
        // Stands for a controller method whose author forgot @RequiresPermission.
    }

    private Map<String, HandlerMethod> adminEndpoints() {
        Map<String, HandlerMethod> found = new HashMap<>();
        mappings.getHandlerMethods().forEach((info, method) -> {
            for (String path : info.getPatternValues().stream().filter(p -> p.startsWith("/admin/")).collect(toSet())) {
                info.getMethodsCondition().getMethods().forEach(verb -> found.put(verb + " " + path, method));
            }
        });
        return found;
    }

    private MockHttpServletResponse askGuard(MockHttpSession session, HandlerMethod endpoint) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setSession(session);
        MockHttpServletResponse response = new MockHttpServletResponse();
        assertThat(guard.preHandle(request, response, endpoint)).isEqualTo(response.getStatus() == 200);
        return response;
    }

    @Test
    void meSaysTheRolesAndWhatTheyAllow() throws Exception {
        mvc.perform(get("/admin/api/me").session(session(newUser(DEVELOPER))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.admin").value(false))
                .andExpect(jsonPath("$.roles", containsInAnyOrder("DEVELOPER")))
                .andExpect(jsonPath("$.permissions",
                        containsInAnyOrder("console:use", "agents:read", "agents:register")));
    }

    @Test
    void severalRolesAllowWhatAnyOfThemAllows() throws Exception {
        User both = newUser(DEVELOPER);
        TestRoles.give(jdbc, both.getId(), AUDITOR);
        MockHttpSession session = session(both);

        mvc.perform(get("/admin/api/audit").session(session)).andExpect(status().isOk());
        mvc.perform(get("/admin/api/agents/options").session(session)).andExpect(status().isOk());
        mvc.perform(post("/admin/api/keys/rotate").session(session).with(csrf())).andExpect(status().isForbidden());
    }

    // Changing roles

    @Test
    void aRoleWorksAndStopsWorkingAtTheNextRequestOfTheSameSession() throws Exception {
        User user = signup();
        MockHttpSession session = session(user);
        mvc.perform(get("/admin/api/audit").session(session)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("forbidden"));

        changeRoles(user, "\"AUDITOR\"").andExpect(status().isNoContent());
        mvc.perform(get("/admin/api/audit").session(session)).andExpect(status().isOk());

        changeRoles(user, "").andExpect(status().isNoContent());
        mvc.perform(get("/admin/api/audit").session(session)).andExpect(status().isForbidden());
    }

    @Test
    void aRoleChangeIsAuditedOnceWithTheRolesBeforeAndAfter() throws Exception {
        User user = newUser(DEVELOPER);

        changeRoles(user, "\"AUDITOR\",\"ADMIN\"").andExpect(status().isNoContent());
        changeRoles(user, "\"ADMIN\",\"AUDITOR\"").andExpect(status().isNoContent());

        List<String> details = jdbc.queryForList("""
                select details::text from audit_events
                where event_type = 'admin.roles_changed' and user_id = ?""", String.class, user.getId());
        assertThat(details).hasSize(1);
        assertThat((Object) JsonPath.read(details.getFirst(), "$.before")).isEqualTo(List.of("DEVELOPER"));
        assertThat((Object) JsonPath.read(details.getFirst(), "$.after")).isEqualTo(List.of("ADMIN", "AUDITOR"));
        assertThat((String) JsonPath.read(details.getFirst(), "$.admin_id")).isEqualTo(admin.getId().toString());
        // Still written for version 1.0.
        assertThat(jdbc.queryForObject("select is_admin from users where id = ?", Boolean.class, user.getId()))
                .isTrue();
    }

    @Test
    void unknownRolesAndMissingListsAreRefused() throws Exception {
        User user = signup();

        changeRoles(user, "\"ROOT\"").andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.roles").exists());
        changeRoles(user, "\"admin\"").andExpect(status().isBadRequest());
        mvc.perform(put("/admin/api/users/" + user.getId() + "/roles").session(session(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void nobodyChangesTheirOwnRoles() throws Exception {
        changeRoles(admin, "\"ADMIN\",\"AUDITOR\"").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("self"));
    }

    @Test
    void aChangeWithoutTheCsrfTokenIsRefused() throws Exception {
        User user = signup();

        mvc.perform(put("/admin/api/users/" + user.getId() + "/roles").session(session(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"ADMIN\"]}"))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from user_roles where user_id = ?", Integer.class,
                user.getId())).isZero();
    }

    /** Another website can make the browser of an administrator send a request, but it cannot read the token. */
    @Test
    void everyChangeInTheConsoleNeedsTheCsrfToken() throws Exception {
        MockHttpSession session = session(admin);
        Set<String> changes = WHO_MAY.keySet().stream().filter(name -> !name.startsWith("GET ")).collect(toSet());
        assertThat(changes).hasSizeGreaterThan(20);
        for (String change : changes) {
            String[] parts = change.split(" ");
            String url = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());

            mvc.perform(request(HttpMethod.valueOf(parts[0]), url).session(session)
                    .contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(result -> assertThat(result.getResponse().getStatus()).as(change).isEqualTo(403));
        }
    }

    @Test
    void twoAdministratorsTakingEachOthersRoleAtOnceLeaveOne() throws Exception {
        for (int round = 0; round < 10; round++) {
            jdbc.update("delete from user_roles");
            User one = newUser(ADMIN);
            User two = newUser(ADMIN);
            CountDownLatch start = new CountDownLatch(1);
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                Future<Integer> first = pool.submit(() -> takeRolesWhen(start, one, two));
                Future<Integer> second = pool.submit(() -> takeRolesWhen(start, two, one));
                start.countDown();
                assertThat(List.of(first.get(), second.get())).containsOnlyOnce(204);
            }
            assertThat(jdbc.queryForObject("select count(*) from user_roles where role = 'ADMIN'", Integer.class))
                    .as("administrators after round " + round).isEqualTo(1);
        }
    }

    private int takeRolesWhen(CountDownLatch start, User actor, User target) throws Exception {
        MockHttpSession session = session(actor);
        start.await();
        return mvc.perform(put("/admin/api/users/" + target.getId() + "/roles").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[]}"))
                .andReturn().getResponse().getStatus();
    }

    // Own agents only

    @Test
    void aDeveloperSeesOnlyTheirOwnAgentsAndAnotherOneIsLikeNoAgent() throws Exception {
        User nimal = newUser(DEVELOPER);
        User other = newUser(DEVELOPER);
        String own = registered(nimal);
        String foreign = registered(other);
        MockHttpSession session = session(nimal);

        mvc.perform(get("/admin/api/agents").session(session))
                .andExpect(jsonPath("$[*].id", containsInAnyOrder(own)));
        mvc.perform(get("/admin/api/agents/" + own).session(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.ownerUserId").value(nimal.getId().toString()));
        String missing = answerTo(session, UUID.randomUUID().toString());
        assertThat(answerTo(session, foreign)).isEqualTo(missing).contains("404");
        mvc.perform(get("/admin/api/agents/" + foreign).session(session(newUser(AUDITOR)))).andExpect(status().isOk());
    }

    private String answerTo(MockHttpSession session, String agentId) throws Exception {
        return mvc.perform(get("/admin/api/agents/" + agentId).session(session)).andReturn().getResponse()
                .getContentAsString().replace(agentId, "ID");
    }

    @Test
    void aDeveloperIsAlwaysTheOwnerAndCannotLearnWhoHasAnAccount() throws Exception {
        MockHttpSession session = session(newUser(DEVELOPER));
        String somebody = register(session, signup().getId().toString(), "[]", "\"doctors:read\"")
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();
        String nobody = register(session, UUID.randomUUID().toString(), "[]", "\"doctors:read\"")
                .andExpect(status().isBadRequest()).andReturn().getResponse().getContentAsString();

        assertThat(somebody).isEqualTo(nobody).contains("ownerUserId");
    }

    @Test
    void nobodyRegistersAnAgentThatPaysWithoutAsking() throws Exception {
        User developer = newUser(DEVELOPER);

        for (User who : List.of(developer, admin)) {
            register(session(who), who.getId().toString(), "[]", "\"payments:write\"")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.riskyScopes").value(
                            "payments:write always needs the person's approval"));
        }
        register(session(developer), developer.getId().toString(), "[\"payments:write\"]", "\"payments:write\"")
                .andExpect(status().isCreated());
    }

    private String registered(User owner) throws Exception {
        return JsonPath.read(register(session(owner), owner.getId().toString(), "[]", "\"doctors:read\"")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.agent.id");
    }

    private ResultActions register(MockHttpSession session, String owner, String risky, String allowed)
            throws Exception {
        return mvc.perform(post("/admin/api/agents").session(session).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Helper\",\"ownerUserId\":\"" + owner + "\",\"allowedScopes\":[" + allowed
                        + "],\"riskyScopes\":" + risky + ",\"redirectUris\":[\"http://localhost:3000/callback\"],"
                        + "\"expiresAt\":\"" + Instant.now().plus(Duration.ofDays(30))
                        + "\",\"allowedResources\":[\"https://mcp.medibot.local\"]}"));
    }

    private ResultActions changeRoles(User user, String roles) throws Exception {
        return mvc.perform(put("/admin/api/users/" + user.getId() + "/roles").session(session(admin)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[" + roles + "]}"));
    }

    private User signup() {
        return signupService.signup("role-" + UUID.randomUUID() + "@example.com", PASSWORD);
    }

    private User newUser(Role role) {
        User user = signup();
        TestRoles.give(jdbc, user.getId(), role);
        return user;
    }

    private static MockHttpSession session(User user) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionKeys.USER_ID, user.getId());
        session.setAttribute(SessionKeys.AUTH_TIME, Instant.now());
        session.setAttribute(SessionKeys.LOGIN_METHOD, "passkey");
        return session;
    }
}
