package lk.agentpass.roles;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;

/**
 * The fixed console roles and what each may do (ADR 0006). An account can have several; it may then do what any of
 * them allows.
 */
public enum Role {

    /** Everything. */
    ADMIN(EnumSet.allOf(Permission.class)),

    /** Registers agents as their owner, and sees only those. */
    DEVELOPER(EnumSet.of(Permission.CONSOLE_USE, Permission.AGENTS_READ, Permission.AGENTS_REGISTER)),

    /** Sees everything, changes nothing. */
    AUDITOR(EnumSet.of(Permission.CONSOLE_USE, Permission.AGENTS_READ, Permission.AGENTS_READ_ANY,
            Permission.POLICIES_READ, Permission.USERS_READ, Permission.APPS_READ, Permission.CONSENTS_READ,
            Permission.KEYS_READ, Permission.AUDIT_READ));

    private final Set<Permission> permissions;

    Role(Set<Permission> permissions) {
        this.permissions = Collections.unmodifiableSet(permissions);
    }

    public Set<Permission> permissions() {
        return permissions;
    }

    /** What an account with these roles may do. */
    public static Set<Permission> permissionsOf(Collection<Role> roles) {
        Set<Permission> all = EnumSet.noneOf(Permission.class);
        roles.forEach(role -> all.addAll(role.permissions));
        return all;
    }

    /** The role with exactly this name ({@code ADMIN}); empty for anything else. */
    public static Optional<Role> of(String name) {
        return Arrays.stream(values()).filter(role -> role.name().equals(name)).findFirst();
    }
}
