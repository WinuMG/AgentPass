package lk.agentpass.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import lk.agentpass.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The signing key and {@code /jwks.json} against a real PostgreSQL (FR-03, FR-04, Day 6).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class KeyServiceTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private KeyService keyService;

    @Autowired
    private SigningKeyRepository keys;

    @Autowired
    private SecretBox secretBox;

    @Autowired
    private Clock clock;

    @Test
    void jwksShowsOnePublicEcKey() throws Exception {
        String kid = keyService.activeSigningKey().getKeyID();

        String body = mvc.perform(get("/jwks.json"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andExpect(jsonPath("$.keys.length()").value(1))
                .andExpect(jsonPath("$.keys[0].kty").value("EC"))
                .andExpect(jsonPath("$.keys[0].crv").value("P-256"))
                .andExpect(jsonPath("$.keys[0].x").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].y").isNotEmpty())
                .andExpect(jsonPath("$.keys[0].kid").value(kid))
                .andExpect(jsonPath("$.keys[0].use").value("sig"))
                .andExpect(jsonPath("$.keys[0].alg").value("ES256"))
                .andExpect(jsonPath("$.keys[0].d").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("\"d\"").doesNotContain(keyService.activeSigningKey().getD().toString());
    }

    @Test
    void aSignatureMadeWithTheActiveKeyChecksOutWithThePublishedKey() throws Exception {
        ECKey signingKey = keyService.activeSigningKey();
        JWSObject jws = new JWSObject(
                new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(signingKey.getKeyID()).build(),
                new Payload("hello"));
        jws.sign(new ECDSASigner(signingKey));

        JWKSet published = JWKSet.parse(mvc.perform(get("/jwks.json")).andReturn().getResponse().getContentAsString());
        ECKey publicKey = (ECKey) published.getKeyByKeyId(signingKey.getKeyID());

        assertThat(publicKey.isPrivate()).isFalse();
        assertThat(JWSObject.parse(jws.serialize()).verify(new ECDSAVerifier(publicKey))).isTrue();
    }

    @Test
    void anotherStartDoesNotCreateASecondKey() {
        String kid = keyService.activeSigningKey().getKeyID();

        KeyService secondInstance = new KeyService(keys, secretBox, clock);
        secondInstance.run(null);

        assertThat(secondInstance.activeSigningKey().getKeyID()).isEqualTo(kid);
        assertThat(keys.findByStatusInOrderByCreatedAtDesc(List.of(SigningKey.STATUS_ACTIVE))).hasSize(1);
    }

    @Test
    void theStoredPrivateKeyIsEncrypted() {
        ECKey active = keyService.activeSigningKey();
        SigningKey row = keys.findById(active.getKeyID()).orElseThrow();
        String stored = new String(row.getPrivateKeyEncrypted(), StandardCharsets.ISO_8859_1);

        assertThat(row.getStatus()).isEqualTo(SigningKey.STATUS_ACTIVE);
        assertThat(row.getAlgorithm()).isEqualTo("ES256");
        assertThat(row.getPrivateKeyEncrypted()[0]).isNotEqualTo((byte) '{');
        assertThat(stored).doesNotContain(active.getD().toString()).doesNotContain("\"d\"");
        assertThat(row.getPublicJwk()).doesNotContain("\"d\"");
    }

    @Test
    void thePrivateKeyOpensOnlyForItsOwnKid() {
        SigningKey row = keys.findById(keyService.activeSigningKey().getKeyID()).orElseThrow();

        assertThat(secretBox.decrypt(row.getPrivateKeyEncrypted(), KeyService.context(row.getKid()))).isNotEmpty();
        assertThatThrownBy(() -> secretBox.decrypt(row.getPrivateKeyEncrypted(), KeyService.context("other-kid")))
                .isInstanceOf(SecretBoxException.class);
    }
}
