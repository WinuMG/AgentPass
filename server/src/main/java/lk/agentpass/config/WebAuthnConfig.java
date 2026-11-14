package lk.agentpass.config;

import com.yubico.webauthn.CredentialRepository;
import com.yubico.webauthn.RelyingParty;
import com.yubico.webauthn.data.AttestationConveyancePreference;
import com.yubico.webauthn.data.RelyingPartyIdentity;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The WebAuthn relying party (Yubico java-webauthn-server): AgentPass as the site passkeys belong to.
 *
 * <ul>
 *   <li>Origins must match exactly, port included ({@code allowOriginPort} stays off).</li>
 *   <li>No attestation is asked for: we do not need to know the device model.</li>
 *   <li>The signature counter is checked: a counter that goes backwards hints at a cloned authenticator.</li>
 * </ul>
 */
@Configuration(proxyBeanMethods = false)
public class WebAuthnConfig {

    @Bean
    RelyingParty relyingParty(AgentPassProperties properties, CredentialRepository credentials) {
        WebAuthnSettings settings = properties.webauthn();
        return RelyingParty.builder()
                .identity(RelyingPartyIdentity.builder().id(settings.rpId()).name(settings.rpName()).build())
                .credentialRepository(credentials)
                .origins(Set.copyOf(settings.origins()))
                .attestationConveyancePreference(AttestationConveyancePreference.NONE)
                .allowOriginPort(false)
                .allowOriginSubdomain(false)
                .validateSignatureCounter(true)
                .build();
    }
}
