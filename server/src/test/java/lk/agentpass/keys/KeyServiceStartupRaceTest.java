package lk.agentpass.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Two AgentPass instances start at the same moment with an empty {@code signing_keys} table.
 */
class KeyServiceStartupRaceTest {

    @Test
    void theInstanceThatLosesTheInsertUsesTheWinnersKey() throws Exception {
        SecretBox secretBox = new SecretBox(new byte[32]);
        ECKey winner = new ECKeyGenerator(Curve.P_256).keyID("winner-kid").generate();
        SigningKey winnerRow = SigningKey.active("winner-kid", "ES256",
                secretBox.encrypt(winner.toJSONString().getBytes(StandardCharsets.UTF_8),
                        KeyService.context("winner-kid")),
                winner.toPublicJWK().toJSONString(), Instant.now());

        SigningKeyRepository keys = mock(SigningKeyRepository.class);
        when(keys.findByStatus(SigningKey.STATUS_ACTIVE)).thenReturn(Optional.empty(), Optional.of(winnerRow));
        when(keys.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("ux_signing_keys_one_active"));

        KeyService loser = new KeyService(keys, secretBox, Clock.systemUTC());

        assertThat(loser.activeSigningKey()).isEqualTo(winner);
    }
}
