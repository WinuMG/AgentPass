package lk.agentpass.authn.totp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.samstevens.totp.code.DefaultCodeGenerator;
import dev.samstevens.totp.code.HashingAlgorithm;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import lk.agentpass.audit.AuditService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Code checking with a fixed clock: the window, the format, and the setup helpers.
 */
class TotpServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-25T10:00:15Z");
    private static final long STEP = NOW.getEpochSecond() / 30;

    private final TotpService service = new TotpService(mock(TotpSecretRepository.class), null,
            Clock.fixed(NOW, ZoneOffset.UTC), mock(AuditService.class));
    private final String secret = service.newSecret();

    @Test
    void secretsAre160BitsOfBase32() {
        assertThat(secret).matches("[A-Z2-7]{32}");
        assertThat(service.newSecret()).isNotEqualTo(secret);
    }

    @ParameterizedTest
    @ValueSource(longs = {-1, 0, 1})
    void oneStepOfClockDifferenceIsAccepted(long offset) throws Exception {
        assertThat(service.matchingStep(secret, code(STEP + offset))).hasValue(STEP + offset);
    }

    @ParameterizedTest
    @ValueSource(longs = {-3, -2, 2, 3})
    void codesFurtherAwayAreRefused(long offset) throws Exception {
        assertThat(service.matchingStep(secret, code(STEP + offset))).isEmpty();
    }

    @Test
    void spacesAreAllowedButNothingElse() throws Exception {
        String code = code(STEP);

        assertThat(service.matchingStep(secret, code.substring(0, 3) + " " + code.substring(3))).hasValue(STEP);
        assertThat(service.matchingStep(secret, code + "0")).isEmpty();
        assertThat(service.matchingStep(secret, code.substring(1))).isEmpty();
        assertThat(service.matchingStep(secret, "12345a")).isEmpty();
        assertThat(service.matchingStep(secret, "")).isEmpty();
        assertThat(service.matchingStep(secret, null)).isEmpty();
    }

    @Test
    void aCodeForAnotherSecretIsRefused() throws Exception {
        String other = service.newSecret();

        assertThat(service.matchingStep(other, code(STEP))).isEmpty();
    }

    @Test
    void theQrLinkFollowsTheKeyUriFormat() {
        String uri = service.otpauthUri("kasun+test@example.com", secret);

        assertThat(uri).startsWith("otpauth://totp/AgentPass%3Akasun%2Btest%40example.com?")
                .contains("secret=" + secret)
                .contains("issuer=AgentPass")
                .contains("algorithm=SHA1")
                .contains("digits=6")
                .contains("period=30");
    }

    @Test
    void theQrCodeIsAPng() {
        byte[] png = service.qrPng("kasun@example.com", secret);

        assertThat(png).startsWith(0x89, 'P', 'N', 'G');
    }

    @Test
    void theSecretIsShownInGroupsOfFour() {
        assertThat(TotpSetupController.grouped("ABCDEFGHIJKLMNOP")).isEqualTo("ABCD EFGH IJKL MNOP");
    }

    @Test
    void holdersOfASecretNeverPrintIt() {
        assertThat(new PendingTotpSetup(secret, NOW, 0).toString()).doesNotContain(secret);
        assertThat(new TotpSetupController.SetupView(secret, "otpauth://x?secret=" + secret).toString())
                .doesNotContain(secret);
    }

    private String code(long step) throws Exception {
        return new DefaultCodeGenerator(HashingAlgorithm.SHA1, 6).generate(secret, step);
    }
}
