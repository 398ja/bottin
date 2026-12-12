package xyz.tcheeric.bottin.api.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import xyz.tcheeric.bottin.api.config.SecurityConfig;
import xyz.tcheeric.bottin.core.model.SettingsData;
import xyz.tcheeric.bottin.service.SettingsService;

import org.springframework.http.MediaType;
import xyz.tcheeric.bottin.core.exception.RelaySetVersionConflictException;
import xyz.tcheeric.bottin.core.model.DefaultRelay;
import xyz.tcheeric.bottin.core.model.RelayMarker;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Unit tests for SettingsController.
 *
 * <p>The client server is this endpoint's only consumer, so the tests pin the
 * payload shape it depends on, including what is deliberately absent from it.
 */
@WebMvcTest(SettingsController.class)
@Import(SecurityConfig.class)
class SettingsControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SettingsService settingsService;

    /**
     * Tests that a configured deployment's media server and both relay lists are
     * served, which is everything the client needs to render and publish.
     */
    @Test
    @WithMockUser(roles = "API")
    void shouldServeMediaServerAndBothRelayListsWhenConfigured() throws Exception {
        // Arrange
        when(settingsService.find()).thenReturn(configuredSettings());

        // Act & Assert
        mockMvc.perform(get("/api/v1/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blossomUrl").value("https://blossom.example"))
                .andExpect(jsonPath("$.defaultRelays[0]").value("ws://relay-a:7777"))
                .andExpect(jsonPath("$.discoveryRelays[0]").value("wss://relay.damus.io"));
    }

    /**
     * Tests that the rate limit is not published. The API is its only consumer,
     * and exposing it would invite a second one.
     */
    @Test
    @WithMockUser(roles = "API")
    void shouldOmitTheRateLimitFromThePayload() throws Exception {
        // Arrange
        when(settingsService.find()).thenReturn(configuredSettings());

        // Act & Assert
        mockMvc.perform(get("/api/v1/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rateLimitPerMinute").doesNotExist());
    }

    /**
     * Tests that an unconfigured media server is served as null rather than
     * omitted or guessed, so the client can disable uploads for a stated reason.
     */
    @Test
    @WithMockUser(roles = "API")
    void shouldServeNullMediaServerWhenUnconfigured() throws Exception {
        // Arrange
        when(settingsService.find()).thenReturn(unconfiguredSettings());

        // Act & Assert
        mockMvc.perform(get("/api/v1/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blossomUrl").doesNotExist());
    }

    /**
     * Tests that unconfigured relay lists are served as empty arrays, so the
     * client never has to distinguish absent from empty.
     */
    @Test
    @WithMockUser(roles = "API")
    void shouldServeEmptyArraysWhenNoRelaysConfigured() throws Exception {
        // Arrange
        when(settingsService.find()).thenReturn(unconfiguredSettings());

        // Act & Assert
        mockMvc.perform(get("/api/v1/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultRelays").isArray())
                .andExpect(jsonPath("$.defaultRelays").isEmpty())
                .andExpect(jsonPath("$.discoveryRelays").isArray())
                .andExpect(jsonPath("$.discoveryRelays").isEmpty());
    }

    /**
     * Tests that the deployment's relay and media topology is not public. It is
     * not secret, but it is not the public's business either.
     */
    @Test
    void shouldRejectCallersWithoutTheApiRole() throws Exception {
        // Act & Assert
        mockMvc.perform(get("/api/v1/settings"))
                .andExpect(status().isUnauthorized());
    }

    // #29: the console's credential replaces the set and gets back the set with markers and the new version.
    @Test
    @WithMockUser(roles = "RELAY_SET")
    void shouldReplaceRelaySetForTheConsoleRole() throws Exception {
        List<DefaultRelay> set = List.of(new DefaultRelay("wss://r1.example", RelayMarker.BOTH));
        when(settingsService.updateDefaultRelaySet(eq(set), eq(3L))).thenReturn(SettingsData.builder()
                .defaultRelays(List.of("wss://r1.example")).defaultRelaysVersion(4).build());

        mockMvc.perform(put("/api/v1/settings/default-relays").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relays\":[{\"url\":\"wss://r1.example\",\"marker\":\"BOTH\"}],\"expectedVersion\":3}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaultRelaysVersion").value(4))
                .andExpect(jsonPath("$.defaultRelaySet[0].url").value("wss://r1.example"))
                .andExpect(jsonPath("$.defaultRelaySet[0].marker").value("BOTH"));
    }

    // #29: the plain API credential (the client UI's) cannot change what every wallet publishes.
    @Test
    @WithMockUser(roles = "API")
    void shouldForbidRelaySetWriteForTheApiRole() throws Exception {
        mockMvc.perform(put("/api/v1/settings/default-relays").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relays\":[],\"expectedVersion\":0}"))
                .andExpect(status().isForbidden());
        verify(settingsService, never()).updateDefaultRelaySet(any(), anyLong());
    }

    // #29: a stale version is a 409, so the console can tell the staff member to reload.
    @Test
    @WithMockUser(roles = "RELAY_SET")
    void shouldAnswerConflictForStaleVersion() throws Exception {
        when(settingsService.updateDefaultRelaySet(any(), anyLong())).thenThrow(new RelaySetVersionConflictException(1, 2));

        mockMvc.perform(put("/api/v1/settings/default-relays").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relays\":[{\"url\":\"wss://r1.example\",\"marker\":\"BOTH\"}],\"expectedVersion\":1}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("RELAY_SET_VERSION_CONFLICT"));
    }

    // #29: a save without the version it replaces is refused rather than treated as version 0.
    @Test
    @WithMockUser(roles = "RELAY_SET")
    void shouldRejectSaveWithoutExpectedVersion() throws Exception {
        mockMvc.perform(put("/api/v1/settings/default-relays").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"relays\":[]}"))
                .andExpect(status().isBadRequest());
    }

    private SettingsData configuredSettings() {
        return SettingsData.builder()
                .blossomUrl("https://blossom.example")
                .defaultRelays(List.of("ws://relay-a:7777"))
                .discoveryRelays(List.of("wss://relay.damus.io"))
                .rateLimitPerMinute(30)
                .updatedAt(Instant.parse("2026-08-01T12:00:00Z"))
                .build();
    }

    private SettingsData unconfiguredSettings() {
        return SettingsData.builder()
                .rateLimitPerMinute(30)
                .updatedAt(Instant.parse("2026-08-01T12:00:00Z"))
                .build();
    }
}
