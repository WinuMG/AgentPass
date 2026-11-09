package lk.agentpass.keys;

import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import lk.agentpass.config.AgentPassProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Locks and unlocks secrets with the master key, using AES-256-GCM.
 *
 * <p>Output format: {@code IV (12 bytes) || ciphertext || tag (16 bytes)}. Every call uses a fresh random IV: GCM
 * is broken if an IV is ever reused with the same key. The {@code context} (GCM "additional authenticated data") is
 * not stored but must be the same to decrypt, so an encrypted value only opens in the place it was made for, for
 * example {@code "signing_key:<kid>"}.
 */
@Component
public class SecretBox {

    static final int IV_BYTES = 12;
    static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final SecureRandom random = new SecureRandom();
    private final SecretKey key;

    @Autowired
    public SecretBox(AgentPassProperties properties) {
        this(properties.masterKey().bytes());
    }

    /** Takes the 32 key bytes and wipes the given array. */
    SecretBox(byte[] keyBytes) {
        try {
            this.key = new SecretKeySpec(keyBytes, "AES");
        } finally {
            Arrays.fill(keyBytes, (byte) 0);
        }
    }

    public byte[] encrypt(byte[] plaintext, byte[] context) {
        byte[] iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(context);
            byte[] sealed = cipher.doFinal(plaintext);
            byte[] box = new byte[IV_BYTES + sealed.length];
            System.arraycopy(iv, 0, box, 0, IV_BYTES);
            System.arraycopy(sealed, 0, box, IV_BYTES, sealed.length);
            return box;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM encryption is not available", e);
        }
    }

    /**
     * @throws SecretBoxException if the data was changed, or the key or context is not the one used to encrypt
     */
    public byte[] decrypt(byte[] box, byte[] context) {
        if (box == null || box.length < IV_BYTES + TAG_BITS / 8) {
            throw new SecretBoxException("Encrypted value is too short");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, box, 0, IV_BYTES));
            cipher.updateAAD(context);
            return cipher.doFinal(box, IV_BYTES, box.length - IV_BYTES);
        } catch (AEADBadTagException e) {
            throw new SecretBoxException("Cannot decrypt: wrong master key, wrong context or the data was changed");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("AES-GCM decryption is not available", e);
        }
    }
}
