package lk.agentpass.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lk.agentpass.oauth.RefreshResult.Rotated;
import lk.agentpass.oauth.RefreshTokenService.IssuedRefreshToken;
import lk.agentpass.oauth.TokenController.TokenResponse;
import lk.agentpass.oauth.TokenService.AccessToken;
import org.junit.jupiter.api.Test;

/**
 * Threat model, "tokens leak through logs": every object that holds a token prints without it, so logging one by
 * accident (a debug line, an exception message) does not expose a usable token.
 */
class TokenRedactionTest {

    private static final String ACCESS = "eyJhbGciOiJFUzI1NiJ9.access-token-body.signature";
    private static final String ID = "eyJhbGciOiJFUzI1NiJ9.id-token-body.signature";
    private static final String REFRESH = "Zm9vYmFyYmF6cXV4LXJlZnJlc2gtdG9rZW4tdmFsdWU";

    @Test
    void anAccessTokenPrintsWithoutTheJwt() {
        assertThat(new AccessToken(ACCESS, 900, "openid", UUID.randomUUID().toString(), Instant.now()).toString())
                .isEqualTo("AccessToken[expiresIn=900, scope=openid]");
    }

    @Test
    void aTokenAnswerPrintsWithoutAnyToken() {
        String printed = new TokenResponse(ACCESS, "Bearer", 900, "openid", ID, REFRESH).toString();

        assertThat(printed).doesNotContain(ACCESS).doesNotContain(ID).doesNotContain(REFRESH)
                .contains("expiresIn=900");
    }

    @Test
    void refreshTokenResultsPrintOnlyTheRow() {
        RefreshToken row = RefreshToken.firstOfFamily(ClientSecrets.hash(REFRESH), UUID.randomUUID(), "test-app",
                List.of("openid"), Instant.now(), Instant.now(), Instant.now().plusSeconds(60));

        assertThat(new Rotated(REFRESH, row, List.of("openid")).toString()).doesNotContain(REFRESH)
                .startsWith("Rotated[RefreshToken[");
        assertThat(new IssuedRefreshToken(REFRESH, row).toString()).doesNotContain(REFRESH);
        assertThat(row.toString()).doesNotContain(row.getTokenHash());
    }

    @Test
    void clientSecretHashIsLowerCaseHexSha256() {
        // Known answer: SHA-256("abc") from FIPS 180-2.
        assertThat(ClientSecrets.hash("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
