package lk.agentpass.oauth;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Remembers which scopes a user allowed an app (table {@code app_consents}).
 */
@Component
public class AppConsentStore {

    private final JdbcTemplate jdbc;

    public AppConsentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The scopes this user already allowed this app; empty if never asked. */
    public Set<String> grantedScopes(UUID userId, String clientId) {
        List<String[]> rows = jdbc.query(
                "SELECT scopes FROM app_consents WHERE user_id = ? AND client_id = ?",
                (rs, rowNum) -> (String[]) rs.getArray("scopes").getArray(),
                userId, clientId);
        return rows.isEmpty() ? Set.of() : Set.copyOf(Arrays.asList(rows.getFirst()));
    }

    /** Adds scopes to what the user allowed; scopes allowed earlier stay. */
    public void grant(UUID userId, String clientId, Collection<String> scopes) {
        // The PostgreSQL driver sends a String[] as text[].
        jdbc.update("""
                INSERT INTO app_consents (user_id, client_id, scopes) VALUES (?, ?, ?)
                ON CONFLICT (user_id, client_id) DO UPDATE
                SET scopes = ARRAY(SELECT DISTINCT unnest(app_consents.scopes || EXCLUDED.scopes) ORDER BY 1)""",
                userId, clientId, scopes.toArray(String[]::new));
    }
}
