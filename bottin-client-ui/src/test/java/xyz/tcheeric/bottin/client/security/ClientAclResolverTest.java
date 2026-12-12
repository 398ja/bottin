package xyz.tcheeric.bottin.client.security;

import org.junit.jupiter.api.Test;
import xyz.tcheeric.nap.core.AclDecision;

import static org.assertj.core.api.Assertions.assertThat;

class ClientAclResolverTest {

    private static final String HEX = "aedcdde2446e299774cea601043be01ffecd89c8c6393e9a1a4b59b0a3938630";

    private final ClientAclResolver resolver = new ClientAclResolver();

    @Test
    void shouldAdmitAnyProvenKeyAsAUserWithTheClientPermissions() {
        // The client is self-service: every key holder signs in to manage their own records.
        AclDecision decision = resolver.resolve(null, HEX);

        assertThat(decision.allowed()).isTrue();
        assertThat(decision.roles()).containsExactly("user");
        assertThat(decision.permissions()).containsExactly("client.register", "client.relays");
    }

    @Test
    void shouldRefuseASignInThatProvesNoKey() {
        // Attack: a principal with neither a hex key nor an npub must not be admitted as a user.
        assertThat(resolver.resolve(null, null).allowed()).isFalse();
        assertThat(resolver.resolve("not-an-npub", "zz").allowed()).isFalse();
    }
}
