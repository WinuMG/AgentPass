package lk.agentpass.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import lk.agentpass.oauth.ScopeDescriptions;
import org.junit.jupiter.api.Test;

class ServerMetadataTest {

    @Test
    void everyUrlIsBuiltFromTheConfiguredIssuer() {
        Map<String, Object> document = ServerMetadata.build("https://id.example.com");

        assertThat(document.get("issuer")).isEqualTo("https://id.example.com");
        assertThat(document.get("authorization_endpoint")).isEqualTo("https://id.example.com/authorize");
        assertThat(document.get("token_endpoint")).isEqualTo("https://id.example.com/token");
        assertThat(document.get("userinfo_endpoint")).isEqualTo("https://id.example.com/userinfo");
        assertThat(document.get("jwks_uri")).isEqualTo("https://id.example.com/jwks.json");
        assertThat(document.toString()).doesNotContain("localhost");
    }

    @Test
    void scopesComeFromTheSameListAsTheConsentPage() {
        assertThat(ServerMetadata.build("https://id.example.com").get("scopes_supported"))
                .isEqualTo(ScopeDescriptions.supported());
    }

    @Test
    void onlyImplementedFeaturesAreListed() {
        Map<String, Object> document = ServerMetadata.build("https://id.example.com");

        assertThat(document.get("grant_types_supported"))
                .isEqualTo(List.of("authorization_code", "refresh_token", "client_credentials",
                        "urn:ietf:params:oauth:grant-type:token-exchange", "urn:openid:params:grant-type:ciba"));
        assertThat(document.get("response_types_supported")).isEqualTo(List.of("code"));
        assertThat(document.get("code_challenge_methods_supported")).isEqualTo(List.of("S256"));
        assertThat(document.get("revocation_endpoint")).isEqualTo("https://id.example.com/revoke");
        assertThat(document.get("introspection_endpoint")).isEqualTo("https://id.example.com/introspect");
        assertThat(document.get("authorization_response_iss_parameter_supported")).isEqualTo(true);
        assertThat(document.get("backchannel_authentication_endpoint"))
                .isEqualTo("https://id.example.com/bc-authorize");
        assertThat(document.get("backchannel_token_delivery_modes_supported")).isEqualTo(List.of("poll"));
        assertThat(document.get("backchannel_user_code_parameter_supported")).isEqualTo(false);
        assertThat(document.get("authorization_details_types_supported")).isEqualTo(List.of("payment"));
        assertThat(document.get("registration_endpoint")).isEqualTo("https://id.example.com/register");
        assertThat(document.get("prompt_values_supported"))
                .isEqualTo(List.of("none", "login", "consent", "select_account"));
        // Discovery reads a missing request_uri_parameter_supported as true: each is said out loud.
        assertThat(document.get("request_parameter_supported")).isEqualTo(false);
        assertThat(document.get("request_uri_parameter_supported")).isEqualTo(false);
        assertThat(document.get("claims_parameter_supported")).isEqualTo(false);
        assertThat(document).doesNotContainKeys("end_session_endpoint", "client_id_metadata_document_supported");
    }

    @Test
    void theDocumentCannotBeChanged() {
        Map<String, Object> document = ServerMetadata.build("https://id.example.com");

        assertThatThrownBy(() -> document.put("issuer", "https://evil.example"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void anInvalidIssuerStopsTheBuild() {
        assertThatThrownBy(() -> ServerMetadata.build("https://id.example.com/"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
