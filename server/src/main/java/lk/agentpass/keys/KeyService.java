package lk.agentpass.keys;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The token-signing keys (FR-03, FR-04): ES256 (ECDSA on P-256).
 *
 * <p>At startup an active key is created if there is none. The private key is decrypted once and kept in memory;
 * only public keys ever leave this class through {@link #publicJwks()}.
 *
 * <p>Key rotation (FR-17) has three steps, so tokens already given out keep working:
 * <ol>
 *   <li>{@link #createNext()}: a new key with status {@code next}. It is published in {@code /jwks.json} but does
 *       not sign yet, so every API can download it before the first token signed with it arrives.</li>
 *   <li>{@link #promote(Duration)}: the active key becomes {@code retired} (still published, so its tokens still
 *       check out) and the next key becomes {@code active}.</li>
 *   <li>{@link #deleteRetiredBefore(Instant)}: a retired key is deleted once every token it signed has expired.</li>
 * </ol>
 * {@link KeyRotationService} decides when, and writes the audit log.
 */
@Service
public class KeyService implements ApplicationRunner {

    static final JWSAlgorithm ALGORITHM = JWSAlgorithm.ES256;

    private static final Logger LOG = LoggerFactory.getLogger(KeyService.class);
    private static final int KID_BYTES = 16;

    private final SigningKeyRepository keys;
    private final SecretBox secretBox;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final ReentrantLock loadLock = new ReentrantLock();
    private volatile ECKey active;

    public KeyService(SigningKeyRepository keys, SecretBox secretBox, Clock clock) {
        this.keys = keys;
        this.secretBox = secretBox;
        this.clock = clock;
    }

    @Override
    public void run(ApplicationArguments args) {
        activeSigningKey();
    }

    /** The private key that signs tokens now. */
    public ECKey activeSigningKey() {
        ECKey key = active;
        if (key != null) {
            return key;
        }
        loadLock.lock();
        try {
            if (active == null) {
                active = loadOrCreateActive();
            }
            return active;
        } finally {
            loadLock.unlock();
        }
    }

    /**
     * Public keys for {@code /jwks.json} and for checking tokens: the next, active and retired keys, newest first. A
     * token is checked with the key its {@code kid} names, so a token signed before a rotation still checks out.
     */
    public JWKSet publicJwks() {
        List<JWK> published = keys.findByStatusInOrderByCreatedAtDesc(
                        List.of(SigningKey.STATUS_NEXT, SigningKey.STATUS_ACTIVE, SigningKey.STATUS_RETIRED)).stream()
                .map(key -> parse(key.getPublicJwk()).toPublicJWK())
                .toList();
        return new JWKSet(published);
    }

    /** Every key, newest first, without any key material. */
    public List<KeyInfo> list() {
        return keys.findAllByOrderByCreatedAtDesc().stream().map(KeyInfo::of).toList();
    }

    /**
     * Rotation, step 1: a new key that is published but does not sign yet.
     *
     * @throws KeyRotationException {@code NEXT_KEY_EXISTS} if one is already waiting
     */
    public KeyInfo createNext() {
        if (keys.findByStatus(SigningKey.STATUS_NEXT).isPresent()) {
            throw new KeyRotationException(KeyRotationException.Reason.NEXT_KEY_EXISTS);
        }
        ECKey generated = generate();
        try {
            SigningKey saved = keys.saveAndFlush(SigningKey.next(
                    generated.getKeyID(),
                    ALGORITHM.getName(),
                    secretBox.encrypt(generated.toJSONString().getBytes(StandardCharsets.UTF_8),
                            context(generated.getKeyID())),
                    generated.toPublicJWK().toJSONString(),
                    clock.instant()));
            LOG.info("Created next signing key {}", generated.getKeyID());
            return KeyInfo.of(saved);
        } catch (DataIntegrityViolationException e) {
            // Someone else made a next key at the same moment; the unique index kept only theirs.
            throw new KeyRotationException(KeyRotationException.Reason.NEXT_KEY_EXISTS);
        }
    }

    /**
     * Rotation, step 2, in one transaction: active becomes retired, then next becomes active. The order matters: the
     * database allows only one active key at any moment, even inside a transaction.
     *
     * <p>This instance signs with the new key once {@link #refreshActive()} has run after the commit; other instances
     * follow within a minute ({@link KeyRotationJob}). Until then they sign with the retired key, which is still
     * published, so nothing breaks.
     *
     * @param minPublished how long the next key must have been published; APIs cache {@code /jwks.json}, and a token
     *                     signed with a key they have never downloaded would fail there
     * @throws KeyRotationException {@code NO_NEXT_KEY}, or {@code NEXT_KEY_TOO_NEW}
     */
    @Transactional
    public Promoted promote(Duration minPublished) {
        SigningKey next = keys.lockNext()
                .orElseThrow(() -> new KeyRotationException(KeyRotationException.Reason.NO_NEXT_KEY));
        Instant now = clock.instant();
        if (next.getCreatedAt().plus(minPublished).isAfter(now)) {
            throw new KeyRotationException(KeyRotationException.Reason.NEXT_KEY_TOO_NEW);
        }
        String retiredKid = keys.findByStatus(SigningKey.STATUS_ACTIVE).map(SigningKey::getKid).orElse(null);
        keys.retireActive(now);
        if (keys.activate(next.getKid(), now) != 1) {
            throw new IllegalStateException("Signing key " + next.getKid() + " could not be made active");
        }
        LOG.info("Signing key {} is now active; {} is retired", next.getKid(), retiredKid);
        return new Promoted(next.getKid(), retiredKid);
    }

    /**
     * Rotation, step 3: deletes the keys retired before {@code cutoff}. Tokens they signed stop checking out.
     *
     * @return the deleted kids
     */
    public List<String> deleteRetiredBefore(Instant cutoff) {
        List<SigningKey> old = keys.findByStatusAndRetiredAtBefore(SigningKey.STATUS_RETIRED, cutoff);
        keys.deleteAllInBatch(old);
        old.forEach(key -> LOG.info("Deleted retired signing key {}", key.getKid()));
        return old.stream().map(SigningKey::getKid).toList();
    }

    /**
     * Deletes one retired key at once, for a key that leaked: its tokens stop checking out.
     *
     * @return {@code false} if there is no such key
     * @throws KeyRotationException {@code NOT_RETIRED} for the next or the active key
     */
    public boolean deleteRetired(String kid) {
        Optional<SigningKey> key = keys.findById(kid);
        if (key.isEmpty()) {
            return false;
        }
        if (!SigningKey.STATUS_RETIRED.equals(key.get().getStatus())) {
            throw new KeyRotationException(KeyRotationException.Reason.NOT_RETIRED);
        }
        keys.deleteAllInBatch(List.of(key.get()));
        LOG.warn("Deleted retired signing key {} before its time", kid);
        return true;
    }

    /**
     * Signs with whatever key the database says is active: after a promote here, or one on another instance. Cheap
     * when nothing changed (one query, no decryption).
     */
    public void refreshActive() {
        Optional<SigningKey> row = keys.findByStatus(SigningKey.STATUS_ACTIVE);
        if (row.isEmpty()) {
            return;
        }
        ECKey current = active;
        if (current != null && current.getKeyID().equals(row.get().getKid())) {
            return;
        }
        loadLock.lock();
        try {
            active = decrypt(row.get());
        } finally {
            loadLock.unlock();
        }
    }

    /** The encryption context of a key's private part: it decrypts only for this kid. */
    static byte[] context(String kid) {
        return ("signing_key:" + kid).getBytes(StandardCharsets.UTF_8);
    }

    private ECKey loadOrCreateActive() {
        Optional<SigningKey> existing = keys.findByStatus(SigningKey.STATUS_ACTIVE);
        if (existing.isPresent()) {
            return decrypt(existing.get());
        }
        ECKey generated = generate();
        try {
            keys.saveAndFlush(SigningKey.active(
                    generated.getKeyID(),
                    ALGORITHM.getName(),
                    secretBox.encrypt(generated.toJSONString().getBytes(StandardCharsets.UTF_8),
                            context(generated.getKeyID())),
                    generated.toPublicJWK().toJSONString(),
                    clock.instant()));
            LOG.info("Created signing key {}", generated.getKeyID());
            return generated;
        } catch (DataIntegrityViolationException e) {
            // Another instance created the active key at the same moment; the unique index kept only one. Use it.
            return keys.findByStatus(SigningKey.STATUS_ACTIVE).map(this::decrypt).orElseThrow(() -> e);
        }
    }

    private ECKey generate() {
        byte[] kid = new byte[KID_BYTES];
        random.nextBytes(kid);
        try {
            return new ECKeyGenerator(Curve.P_256)
                    .keyID(Base64.getUrlEncoder().withoutPadding().encodeToString(kid))
                    .keyUse(KeyUse.SIGNATURE)
                    .algorithm(ALGORITHM)
                    .generate();
        } catch (JOSEException e) {
            throw new IllegalStateException("Cannot generate an EC P-256 key", e);
        }
    }

    private ECKey decrypt(SigningKey row) {
        byte[] json = secretBox.decrypt(row.getPrivateKeyEncrypted(), context(row.getKid()));
        ECKey key;
        try {
            key = ECKey.parse(new String(json, StandardCharsets.UTF_8));
        } catch (ParseException e) {
            throw new IllegalStateException("Signing key " + row.getKid() + " is not a valid EC JWK");
        } finally {
            Arrays.fill(json, (byte) 0);
        }
        if (!key.isPrivate() || !row.getKid().equals(key.getKeyID())
                || !key.toPublicJWK().equals(parse(row.getPublicJwk()).toPublicJWK())) {
            throw new IllegalStateException("Signing key " + row.getKid() + " does not match its public key");
        }
        return key;
    }

    private static JWK parse(String json) {
        try {
            return JWK.parse(json);
        } catch (ParseException e) {
            throw new IllegalStateException("A stored public key is not a valid JWK", e);
        }
    }

    /** A key as the admin API shows it: never the private or the public key material. */
    public record KeyInfo(String kid, String algorithm, String status, Instant createdAt, Instant activatedAt,
            Instant retiredAt) {

        static KeyInfo of(SigningKey key) {
            return new KeyInfo(key.getKid(), key.getAlgorithm(), key.getStatus(), key.getCreatedAt(),
                    key.getActivatedAt(), key.getRetiredAt());
        }
    }

    /**
     * @param activeKid  the key that signs now
     * @param retiredKid the key that signed before, or {@code null} if there was none
     */
    public record Promoted(String activeKid, String retiredKid) {
    }
}
