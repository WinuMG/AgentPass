package lk.agentpass.authn.passkey;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A passkey device in software, for tests: a real P-256 key pair, real CBOR and real ES256 signatures, answering
 * the options of {@code /api/auth/passkey/.../start} with the JSON a browser's {@code credential.toJSON()} sends.
 * So the tests run the Yubico library's real checks (origin, rp id, challenge, flags, signature, counter), not mocks.
 *
 * <p>The public fields are knobs to break one thing at a time.
 */
public final class SoftwareAuthenticator {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte FLAG_UP = 0x01;
    private static final byte FLAG_UV = 0x04;
    private static final byte FLAG_BE = 0x08;
    private static final byte FLAG_BS = 0x10;
    private static final byte FLAG_AT = 0x40;

    /** The page's origin as the browser reports it. */
    String origin = "http://localhost:8080";
    /** The rp id the device thinks it is talking to. */
    String rpId = "localhost";
    boolean userVerified = true;
    boolean synced = true;
    /** The next signature counter; real synced passkeys often stay at 0. */
    long signCount;
    /** When set, logins send this user handle instead of the registered one. */
    byte[] userHandleOverride;
    boolean corruptSignature;

    public final byte[] credentialId = random(16);
    private final KeyPair keys = newKeyPair();
    private byte[] userHandle;

    /** Answers registration options: creates the credential, like {@code navigator.credentials.create}. */
    public String register(String optionsJson) {
        JsonNode options = JSON.readTree(optionsJson);
        userHandle = base64UrlDecode(options.get("user").get("id").asString());
        byte[] clientData = clientData("webauthn.create", options.get("challenge").asString());
        byte[] authData = concat(rpIdHash(), new byte[] {flags(true)}, counter(),
                new byte[16], // AAGUID: all zeros, as with attestation "none"
                ByteBuffer.allocate(2).putShort((short) credentialId.length).array(), credentialId, coseKey());
        byte[] attestationObject = concat(map(3),
                text("fmt"), text("none"),
                text("attStmt"), map(0),
                text("authData"), bytes(authData));

        ObjectNode response = JSON.createObjectNode()
                .put("clientDataJSON", base64Url(clientData))
                .put("attestationObject", base64Url(attestationObject))
                .put("authenticatorData", base64Url(authData))
                .put("publicKeyAlgorithm", -7)
                .put("publicKey", base64Url(keys.getPublic().getEncoded()));
        response.putArray("transports").add("hybrid").add("internal");
        return credential(response).toString();
    }

    /** Answers login options: signs the challenge, like {@code navigator.credentials.get}. */
    public String login(String optionsJson) {
        JsonNode options = JSON.readTree(optionsJson);
        byte[] clientData = clientData("webauthn.get", options.get("challenge").asString());
        byte[] authData = concat(rpIdHash(), new byte[] {flags(false)}, counter());
        byte[] signature = sign(concat(authData, sha256(clientData)));
        if (corruptSignature) {
            signature[signature.length - 1] ^= 0x01;
        }
        ObjectNode response = JSON.createObjectNode()
                .put("clientDataJSON", base64Url(clientData))
                .put("authenticatorData", base64Url(authData))
                .put("signature", base64Url(signature))
                .put("userHandle", base64Url(userHandleOverride != null ? userHandleOverride : userHandle));
        return credential(response).toString();
    }

    private ObjectNode credential(ObjectNode response) {
        ObjectNode credential = JSON.createObjectNode()
                .put("id", base64Url(credentialId))
                .put("rawId", base64Url(credentialId))
                .put("type", "public-key")
                .put("authenticatorAttachment", "platform");
        credential.set("response", response);
        credential.putObject("clientExtensionResults");
        return credential;
    }

    private byte[] clientData(String type, String challenge) {
        ObjectNode clientData = JSON.createObjectNode()
                .put("type", type)
                .put("challenge", challenge)
                .put("origin", origin)
                .put("crossOrigin", false);
        return clientData.toString().getBytes(StandardCharsets.UTF_8);
    }

    private byte flags(boolean withCredentialData) {
        int flags = FLAG_UP;
        if (userVerified) {
            flags |= FLAG_UV;
        }
        if (synced) {
            flags |= FLAG_BE | FLAG_BS;
        }
        if (withCredentialData) {
            flags |= FLAG_AT;
        }
        return (byte) flags;
    }

    private byte[] counter() {
        return ByteBuffer.allocate(4).putInt((int) signCount).array();
    }

    private byte[] rpIdHash() {
        return sha256(rpId.getBytes(StandardCharsets.UTF_8));
    }

    /** COSE_Key {1: 2 (EC2), 3: -7 (ES256), -1: 1 (P-256), -2: x, -3: y}. */
    private byte[] coseKey() {
        ECPublicKey publicKey = (ECPublicKey) keys.getPublic();
        return concat(map(5),
                integer(1), integer(2),
                integer(3), integer(-7),
                integer(-1), integer(1),
                integer(-2), bytes(unsigned32(publicKey.getW().getAffineX())),
                integer(-3), bytes(unsigned32(publicKey.getW().getAffineY())));
    }

    private byte[] sign(byte[] data) {
        try {
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(keys.getPrivate());
            signer.update(data);
            return signer.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // Minimal CBOR (RFC 8949): only what WebAuthn needs, always definite lengths.

    private static byte[] head(int majorType, long value) {
        int major = majorType << 5;
        if (value < 24) {
            return new byte[] {(byte) (major | value)};
        }
        if (value < 0x100) {
            return new byte[] {(byte) (major | 24), (byte) value};
        }
        if (value < 0x10000) {
            return ByteBuffer.allocate(3).put((byte) (major | 25)).putShort((short) value).array();
        }
        return ByteBuffer.allocate(5).put((byte) (major | 26)).putInt((int) value).array();
    }

    private static byte[] integer(long value) {
        return value >= 0 ? head(0, value) : head(1, -1 - value);
    }

    private static byte[] bytes(byte[] value) {
        return concat(head(2, value.length), value);
    }

    private static byte[] text(String value) {
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        return concat(head(3, utf8.length), utf8);
    }

    private static byte[] map(int entries) {
        return head(5, entries);
    }

    // Helpers

    private static byte[] unsigned32(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] fixed = new byte[32];
        int length = Math.min(raw.length, 32);
        System.arraycopy(raw, raw.length - length, fixed, 32 - length, length);
        return fixed;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static KeyPair newKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    public static String base64Url(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    static byte[] base64UrlDecode(String value) {
        return Base64.getUrlDecoder().decode(value);
    }

    byte[] userHandle() {
        return userHandle == null ? null : Arrays.copyOf(userHandle, userHandle.length);
    }
}
