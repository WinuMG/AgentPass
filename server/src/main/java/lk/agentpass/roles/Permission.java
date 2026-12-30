package lk.agentpass.roles;

/**
 * One thing a person may do in the console. Every admin endpoint names the one it needs
 * ({@code admin.RequiresPermission}).
 */
public enum Permission {

    /** Open the console and see who you are there. Every role has it. */
    CONSOLE_USE("console:use"),

    /** See agents: only the own ones, unless {@link #AGENTS_READ_ANY} is there too. */
    AGENTS_READ("agents:read"),
    AGENTS_READ_ANY("agents:read_any"),
    /** Register an agent: only as its owner, unless {@link #AGENTS_REGISTER_ANY} is there too. */
    AGENTS_REGISTER("agents:register"),
    AGENTS_REGISTER_ANY("agents:register_any"),
    /** Suspend, activate and delete an agent, and make a new secret for it. */
    AGENTS_MANAGE("agents:manage"),

    /** See every policy, and try one in the playground. */
    POLICIES_READ("policies:read"),
    /** Change policies and limits. */
    POLICIES_MANAGE("policies:manage"),

    USERS_READ("users:read"),
    USERS_MANAGE("users:manage"),
    ROLES_MANAGE("roles:manage"),

    APPS_READ("apps:read"),
    APPS_MANAGE("apps:manage"),

    CONSENTS_READ("consents:read"),
    CONSENTS_MANAGE("consents:manage"),

    KEYS_READ("keys:read"),
    KEYS_MANAGE("keys:manage"),

    /** The audit log and the security page. */
    AUDIT_READ("audit:read");

    private final String value;

    Permission(String value) {
        this.value = value;
    }

    /** The name the console sees. */
    public String value() {
        return value;
    }
}
