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

/**
 * The token-signing keys (FR-03, FR-04): ES256 (ECDSA on P-256).
 *
 * <p>At startup an active key is created if there is none. The private key is decrypted once and kept in memory;
 * only public keys ever leave this class through {@link #publicJwks()}.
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

    /** Public keys for {@code /jwks.json}: the active key and the next one, newest first. */
    public JWKSet publicJwks() {
        List<JWK> published = keys.findByStatusInOrderByCreatedAtDesc(
                        List.of(SigningKey.STATUS_ACTIVE, SigningKey.STATUS_NEXT)).stream()
                .map(key -> parse(key.getPublicJwk()).toPublicJWK())
                .toList();
        return new JWKSet(published);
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
}
