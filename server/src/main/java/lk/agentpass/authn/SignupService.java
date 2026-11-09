package lk.agentpass.authn;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Creates password accounts (FR-01).
 *
 * <p>Not {@code @Transactional} on purpose: Argon2id is slow by design, and hashing inside a transaction would hold
 * a database connection for the whole hash. Each repository call runs in its own transaction, and the unique index
 * on {@code lower(email)} is the final guard when two sign-ups for the same email arrive at the same moment.
 */
@Service
public class SignupService {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;

    public SignupService(UserRepository users, PasswordEncoder passwordEncoder) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * Registers a new account. The password is hashed with Argon2id and never stored or logged as given.
     *
     * @throws EmailAlreadyRegisteredException if the email (in any letter case) already has an account
     */
    public User signup(String email, String rawPassword) {
        String normalized = EmailAddress.normalize(email);
        if (users.findByEmailIgnoreCase(normalized).isPresent()) {
            throw new EmailAlreadyRegisteredException();
        }
        User user = User.withPassword(normalized, passwordEncoder.encode(rawPassword));
        try {
            return users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            // Lost a race with a parallel sign-up: the ux_users_email index refused the second row.
            throw new EmailAlreadyRegisteredException(e);
        }
    }
}
