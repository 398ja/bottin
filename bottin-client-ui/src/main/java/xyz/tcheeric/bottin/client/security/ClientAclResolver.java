package xyz.tcheeric.bottin.client.security;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import xyz.tcheeric.bottin.core.nostr.NostrPublicKeys;
import xyz.tcheeric.nap.core.AclDecision;
import xyz.tcheeric.nap.server.AclResolver;

import java.util.List;
import java.util.Optional;

/**
 * Decides who may use the self-service client: anyone who proves control of a Nostr key.
 *
 * <p>The client is where a person registers their own handle and edits their own relays, so there is
 * no list of permitted keys to check a caller against. What each caller may touch is decided by the
 * handlers, which act only on the principal's own records. This resolver therefore admits every proven
 * key with the one {@value #ROLE} role, and refuses a sign-in that proves no key.
 *
 * <p>It exists because nap-spring 0.9.1 (bumped from 0.6.0 by dependabot in a164431) no longer
 * supplies an AclResolver of its own. 0.6.0 registered one that allowed every principal without
 * saying so; 0.9.1 refuses to start without an explicit bean, and offers {@code nap.allow-all-principals}
 * as the opt-in to the old behaviour. The client takes neither: the decision is written down here,
 * with a named role and permissions, where a reviewer can see it and a later change to it shows in the diff.
 * Without this bean bottin-client crash-looped on staging (imani-support-agent#29 deploy, 2026-12-12).
 */
@Slf4j
@Component
public class ClientAclResolver implements AclResolver {

    static final String ROLE = "user";
    static final List<String> PERMISSIONS = List.of("client.register", "client.relays");

    /** Both arguments are the caller's one identity, as NAP supplies it in bech32 and in hex. */
    @Override
    public AclDecision resolve(String npub, String pubkey) {
        Optional<String> proven = NostrPublicKeys.toCanonicalHex(pubkey).or(() -> NostrPublicKeys.toCanonicalHex(npub));
        if (proven.isEmpty()) {
            log.warn("client_signin_rejected reason=no_key_proven");
            return AclDecision.denied("no_key_proven");
        }
        return AclDecision.allowed(List.of(ROLE), PERMISSIONS);
    }
}
