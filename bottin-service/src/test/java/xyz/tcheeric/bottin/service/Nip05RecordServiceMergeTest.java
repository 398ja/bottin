package xyz.tcheeric.bottin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import xyz.tcheeric.bottin.core.model.SettingsData;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link Nip05RecordService#mergeWithDefaults(List)}: the relay
 * hint a new record advertises. Repositories are unused by this method, so the
 * service is constructed with nulls.
 */
class Nip05RecordServiceMergeTest {

    private Nip05RecordService service(List<String> bootstrap, List<String> relaySet) {
        Nip05RecordProperties props = new Nip05RecordProperties();
        props.setDefaultRelays(bootstrap);
        SettingsService settings = mock(SettingsService.class);
        when(settings.find()).thenReturn(SettingsData.builder().defaultRelays(relaySet).build());
        return new Nip05RecordService(null, null, new ObjectMapper(), props, settings, null, null,
                new xyz.tcheeric.bottin.service.handle.HandleProofProperties(),
                new xyz.tcheeric.bottin.service.handle.HandoverProperties());
    }

    // With no relay set yet, an empty caller list gets the bootstrap relay.
    @Test
    void emptyCallerRelays_getConfiguredAppDefault() {
        Nip05RecordService svc = service(List.of("wss://relay.staging.398ja.xyz"), List.of());
        assertThat(svc.mergeWithDefaults(List.of())).containsExactly("wss://relay.staging.398ja.xyz");
    }

    // A null caller list is treated as empty rather than failing.
    @Test
    void nullCallerRelays_getConfiguredAppDefault() {
        Nip05RecordService svc = service(List.of("wss://relay.staging.398ja.xyz"), List.of());
        assertThat(svc.mergeWithDefaults(null)).containsExactly("wss://relay.staging.398ja.xyz");
    }

    // Before a set exists, bootstrap and caller relays are unioned, app relays first.
    @Test
    void callerRelays_unionedAppFirst_withDedup() {
        Nip05RecordService svc = service(List.of("wss://relay.staging.398ja.xyz"), List.of());
        assertThat(svc.mergeWithDefaults(List.of("wss://relay.imani.casa", "wss://relay.staging.398ja.xyz")))
                .containsExactly("wss://relay.staging.398ja.xyz", "wss://relay.imani.casa");
    }

    // With nothing configured, the caller's relays pass through.
    @Test
    void noDefaultConfigured_isPassthrough() {
        Nip05RecordService svc = service(List.of(), List.of());
        assertThat(svc.mergeWithDefaults(List.of("wss://relay.example.com"))).containsExactly("wss://relay.example.com");
    }

    // bottin#61: an empty bootstrap variable binds as [""], which must never reach a record.
    @Test
    void blankBootstrapRelay_isDropped() {
        Nip05RecordService svc = service(List.of(""), List.of());
        assertThat(svc.mergeWithDefaults(List.of("wss://a"))).containsExactly("wss://a");
    }

    // bottin#61: blank and padded caller entries are dropped or trimmed, duplicates collapse.
    @Test
    void blankCallerRelay_isDropped() {
        Nip05RecordService svc = service(List.of("wss://a"), List.of());
        assertThat(svc.mergeWithDefaults(Arrays.asList("wss://a", " ", null))).containsExactly("wss://a");
    }

    // #29: once the console manages a set, the hint is exactly the set, so another env's relay sent by a client is dropped.
    @Test
    void relaySet_replacesCallerAndBootstrapRelays() {
        Nip05RecordService svc = service(List.of("wss://bootstrap"), List.of("wss://r1", "wss://r2"));
        assertThat(svc.mergeWithDefaults(List.of("wss://relay.other-env.example", "")))
                .containsExactly("wss://r1", "wss://r2");
    }
}
