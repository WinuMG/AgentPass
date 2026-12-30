package lk.agentpass.admission;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lk.agentpass.agents.Agent;
import lk.agentpass.agents.AgentAccess;
import lk.agentpass.agents.AgentService.Registered;
import lk.agentpass.authn.User;
import lk.agentpass.ciba.PaymentDetails;
import lk.agentpass.delegation.AgentFixture;
import lk.agentpass.oauth.TokenService;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Asks "may this tool act now?" the way the MediBot tool server does. */
final class ToolCheckFixture {

    static final String URL = "/internal/api/tool-authorizations";
    /** The dev and test client of the MediBot tools. */
    static final String API = "tools-api";
    static final String SECRET = "tools-api-secret";

    private final MockMvc mvc;
    private final TokenService tokens;
    private final AgentAccess agents;
    private final JdbcTemplate jdbc;

    ToolCheckFixture(MockMvc mvc, TokenService tokens, AgentAccess agents, JdbcTemplate jdbc) {
        this.mvc = mvc;
        this.tokens = tokens;
        this.agents = agents;
        this.jdbc = jdbc;
    }

    static String payment(String order, long amount, String payee) {
        return "{\"type\":\"payment\",\"order_id\":\"" + order + "\",\"amount\":" + amount
                + ",\"currency\":\"LKR\",\"payee\":\"" + payee + "\"}";
    }

    ResultActions ask(String token, String action) throws Exception {
        return ask(token, action, null);
    }

    ResultActions ask(String token, String action, String operation) throws Exception {
        return send("{\"token\":\"" + token + "\",\"action\":\"" + action + "\""
                + (operation == null ? "" : ",\"operation\":" + operation) + "}");
    }

    ResultActions send(String body) throws Exception {
        return mvc.perform(post(URL).with(httpBasic(API, SECRET)).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    /** "denied token_inactive": the decision and the reason. */
    static String decision(ResultActions answer) throws Exception {
        String body = answer.andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.decision") + " " + JsonPath.read(body, "$.reasonCode");
    }

    /** The one-time token an approval on the phone gives; {@code details} is null when the agent named nothing. */
    String approval(User person, Registered agent, String scope, List<Map<String, Object>> details) {
        UUID consent = jdbc.queryForObject("select id from consents where user_id = ? and agent_id = ?"
                + " and revoked_at is null", UUID.class, person.getId(), agent.agent().id());
        Agent now = agents.agentOf(agent.agent().clientId()).orElseThrow();
        return tokens.issueSingleUseToken(person.getId(), now, AgentFixture.RESOURCE, List.of(scope), consent,
                Instant.now().plus(Duration.ofHours(1)), Duration.ofMinutes(5), details).value();
    }

    String paymentApproval(User person, Registered agent, String order, long amount, String payee) {
        return approval(person, agent, PaymentDetails.SCOPE,
                new PaymentDetails(order, amount, PaymentDetails.CURRENCY, payee).asClaim());
    }

    /** The audit rows about this agent's tools, oldest first: event, tool, reason, person. */
    List<Map<String, Object>> toolRows(Registered agent) {
        return jdbc.queryForList("""
                select event_type, result, user_id, client_id, scopes::text as scopes, details->>'tool' as tool,
                       details->>'reason' as reason, details->>'reported_by' as reported_by, correlation_id
                from audit_events where event_type like 'mcp.%' and agent_id = ? order by id""", agent.agent().id());
    }
}
