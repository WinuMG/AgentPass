package lk.agentpass.admin;

import java.util.Set;
import java.util.UUID;
import lk.agentpass.authn.User;
import lk.agentpass.roles.Permission;
import lk.agentpass.roles.Role;

/** The person making this request to the admin API, with the roles they have at this moment. */
record ConsoleUser(User user, Set<Role> roles) {

    UUID id() {
        return user.getId();
    }

    boolean may(Permission permission) {
        return roles.stream().anyMatch(role -> role.permissions().contains(permission));
    }
}
