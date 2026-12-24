package lk.agentpass.authn.totp;

import dev.samstevens.totp.code.CodeGenerator;
import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import dev.samstevens.totp.exceptions.CodeGenerationException;
import dev.samstevens.totp.exceptions.QrGenerationException;
import dev.samstevens.totp.qr.QrData;
import dev.samstevens.totp.qr.ZxingPngQrGenerator;
import dev.samstevens.totp.secret.DefaultSecretGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;
import lk.agentpass.audit.AuditEvent;
import lk.agentpass.audit.AuditEventType;
import lk.agentpass.audit.AuditService;
import lk.agentpass.keys.SecretBox;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Time-based one-time codes (RFC 6238, FR-08): SHA-1, 6 digits, 30 seconds, which is what Google Authenticator and
 * every other app support.
 *
 * <ul>
 *   <li>Secrets are 160 bits (32 base32 characters) and stored only encrypted, bound to their user.</li>
 *   <li>A code is accepted for its own 30-second step and one step either side (phone clocks drift).</li>
 *   <li>A code is accepted once: only steps after the last accepted one pass (RFC 6238 Section 5.2).</li>
 * </ul>
 */
@Service
public class TotpService {

    static final int SECRET_CHARS = 32;
    static final int DIGITS = 6;
    static final int PERIOD_SECONDS = 30;
    static final String ISSUER = "AgentPass";

    private static final Pattern CODE = Pattern.compile("\\d{" + DIGITS + "}");

    private final TotpSecretRepository secrets;
    private final SecretBox secretBox;
    private final Clock clock;
    private final AuditService audit;
    private final CodeGenerator codes = new DefaultCodeGenerator(HashingAlgorithm.SHA1, DIGITS);
    private final DefaultSecretGenerator secretGenerator = new DefaultSecretGenerator(SECRET_CHARS);

    public TotpService(TotpSecretRepository secrets, SecretBox secretBox, Clock clock, AuditService audit) {
        this.audit = audit;
        this.secrets = secrets;
        this.secretBox = secretBox;
        this.clock = clock;
    }

    public String newSecret() {
        return secretGenerator.generate();
    }

    /** The {@code otpauth://} link the QR code carries; the library URL-encodes label and issuer. */
    public String otpauthUri(String email, String secret) {
        return qrData(email, secret).getUri();
    }

    public byte[] qrPng(String email, String secret) {
        try {
            return new ZxingPngQrGenerator().generate(qrData(email, secret));
        } catch (QrGenerationException e) {
            throw new IllegalStateException("Cannot draw the QR code", e);
        }
    }

    /**
     * The time step a code belongs to, if it is right for this secret now (one step of clock difference allowed).
     * Does not look at replays; see {@link #verifyAndUse}.
     */
    public OptionalLong matchingStep(String secret, String code) {
        String normalized = normalize(code);
        if (normalized == null) {
            return OptionalLong.empty();
        }
        long now = clock.instant().getEpochSecond() / PERIOD_SECONDS;
        byte[] given = normalized.getBytes(StandardCharsets.US_ASCII);
        OptionalLong matched = OptionalLong.empty();
        // All three steps are always computed, so the time taken does not depend on which one matched.
        for (long step = now - 1; step <= now + 1; step++) {
            if (MessageDigest.isEqual(given, generate(secret, step).getBytes(StandardCharsets.US_ASCII))) {
                matched = OptionalLong.of(step);
            }
        }
        return matched;
    }

    public boolean isEnabled(UUID userId) {
        return secrets.existsByUserIdAndEnabledTrue(userId);
    }

    /**
     * Turns two-step login on, after the user proved with a code that the phone has the secret. Saved together with
     * its audit row.
     *
     * @param confirmedStep the step of the code just used, so it cannot be used again for a login
     */
    @Transactional
    public void enable(UUID userId, String secret, long confirmedStep) {
        byte[] encrypted = secretBox.encrypt(secret.getBytes(StandardCharsets.US_ASCII), context(userId));
        secrets.saveAndFlush(new TotpSecret(userId, encrypted, confirmedStep, clock.instant()));
        audit.record(AuditEvent.of(AuditEventType.TOTP_ENABLED).withUser(userId));
    }

    /**
     * Checks a code for a user with two-step login on and, when right, marks its step as used, all under a row
     * lock: two requests with one code cannot both pass.
     */
    @Transactional
    public boolean verifyAndUse(UUID userId, String code) {
        Optional<TotpSecret> row = secrets.findForUpdate(userId);
        if (row.isEmpty() || !row.get().isEnabled()) {
            return false;
        }
        String secret = new String(secretBox.decrypt(row.get().getSecretEncrypted(), context(userId)),
                StandardCharsets.US_ASCII);
        OptionalLong step = matchingStep(secret, code);
        if (step.isEmpty() || step.getAsLong() <= row.get().getLastUsedStep()) {
            return false;
        }
        row.get().useStep(step.getAsLong());
        return true;
    }

    /** The user turns their own two-step login off, saved together with its audit row. */
    @Transactional
    public void disableOwn(UUID userId) {
        disable(userId);
        audit.record(AuditEvent.of(AuditEventType.TOTP_DISABLED).withUser(userId));
    }

    /** Removes the secret; the caller writes the audit row that says why (an admin's reset). */
    @Transactional
    public void disable(UUID userId) {
        secrets.deleteById(userId);
    }

    /**
     * Encrypts a secret whose setup is not confirmed yet, for the session (which lives in Redis). Bound to the user
     * and to "pending", so it never opens as anyone's stored secret or for another user.
     *
     * @return Base64 of the encrypted secret
     */
    public String sealPending(UUID userId, String secret) {
        return Base64.getEncoder().encodeToString(
                secretBox.encrypt(secret.getBytes(StandardCharsets.US_ASCII), pendingContext(userId)));
    }

    /** The secret {@link #sealPending} encrypted for this user. */
    public String openPending(UUID userId, String sealed) {
        return new String(secretBox.decrypt(Base64.getDecoder().decode(sealed), pendingContext(userId)),
                StandardCharsets.US_ASCII);
    }

    private static byte[] pendingContext(UUID userId) {
        return ("totp-pending:" + userId).getBytes(StandardCharsets.UTF_8);
    }

    /** A secret encrypted for one user does not open for another, even if the row is copied. */
    static byte[] context(UUID userId) {
        return ("totp:" + userId).getBytes(StandardCharsets.UTF_8);
    }

    /** Six digits, spaces allowed ("123 456"); anything else is not a code. */
    static String normalize(String code) {
        if (code == null) {
            return null;
        }
        String digits = code.replace(" ", "");
        return CODE.matcher(digits).matches() ? digits : null;
    }

    private String generate(String secret, long step) {
        try {
            return codes.generate(secret, step);
        } catch (CodeGenerationException e) {
            throw new IllegalStateException("Cannot compute a TOTP code", e);
        }
    }

    private static QrData qrData(String email, String secret) {
        // Key URI format: "Issuer:account" as the label AND the issuer parameter, so every app shows "AgentPass".
        return new QrData.Builder()
                .label(ISSUER + ":" + email)
                .secret(secret)
                .issuer(ISSUER)
                .algorithm(HashingAlgorithm.SHA1)
                .digits(DIGITS)
                .period(PERIOD_SECONDS)
                .build();
    }
}
