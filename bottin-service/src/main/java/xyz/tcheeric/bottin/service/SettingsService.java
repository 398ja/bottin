package xyz.tcheeric.bottin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.tcheeric.bottin.core.exception.RelaySetVersionConflictException;
import xyz.tcheeric.bottin.core.exception.SettingsNotFoundException;
import xyz.tcheeric.bottin.core.model.DefaultRelay;
import xyz.tcheeric.bottin.core.model.RelayMarker;
import xyz.tcheeric.bottin.core.model.SettingsData;
import xyz.tcheeric.bottin.persistence.entity.SettingsEntity;
import xyz.tcheeric.bottin.persistence.repository.SettingsRepository;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Service managing the deployment's admin-maintained settings: the media server,
 * the system relays, the profile discovery relays, and the public rate limit.
 *
 * <p>The relay-scheme rule lives here rather than only on the admin form, so
 * that no caller can store a URL a Nostr client could never connect to.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SettingsService {

    private static final String EMPTY_RELAYS_JSON = "[]";

    /**
     * Nostr relays speak WebSocket, so a relay URL that is not {@code ws://} or
     * {@code wss://} is unreachable no matter what else is configured.
     */
    private static final Pattern RELAY_URL = Pattern.compile("wss?://\\S+");

    /** NIP-65 advises keeping the list small; more relays only slow every publish. */
    static final int MAX_RELAY_SET_SIZE = 8;

    private static final Pattern SECURE_RELAY_URL = Pattern.compile("wss://[^\\s/?#]+(/\\S*)?");
    private static final String EMPTY_MARKERS_JSON = "{}";

    private final SettingsRepository settingsRepository;
    private final ObjectMapper objectMapper;
    private final ApplicationEventPublisher events;

    /**
     * Retrieves the deployment settings.
     */
    @Transactional(readOnly = true)
    public SettingsData find() {
        return toSettingsData(loadSettings());
    }

    /**
     * Stores the deployment settings and returns them as persisted.
     *
     * <p>Both relay lists are normalised before anything is read or written, so
     * a rejected URL leaves the stored settings untouched rather than applying
     * in part.
     */
    @Transactional
    public SettingsData update(SettingsData settings) {
        List<String> systemRelays = normalizeRelays(settings.getDefaultRelays());
        List<String> discoveryRelays = normalizeRelays(settings.getDiscoveryRelays());

        SettingsEntity entity = loadSettings();
        List<String> previous = deserializeRelays(entity.getDefaultRelaysJson());
        entity.setBlossomUrl(trimToNull(settings.getBlossomUrl()));
        if (!previous.equals(systemRelays)) {
            // The admin form edits URLs only, so a kept URL keeps its marker and a new one is read and write.
            Map<String, RelayMarker> markers = new LinkedHashMap<>(deserializeMarkers(entity.getDefaultRelayMarkersJson()));
            markers.keySet().retainAll(systemRelays);
            entity.setDefaultRelaysJson(serializeRelays(systemRelays));
            entity.setDefaultRelayMarkersJson(serializeMarkers(markers));
            entity.setDefaultRelaysVersion(entity.getDefaultRelaysVersion() + 1);
        }
        entity.setDiscoveryRelaysJson(serializeRelays(discoveryRelays));
        entity.setRateLimitPerMinute(settings.getRateLimitPerMinute());

        entity = settingsRepository.save(entity);

        log.info("settings_updated media_server_configured={} system_relays={} discovery_relays={} rate_limit_per_minute={}",
                entity.getBlossomUrl() != null, systemRelays.size(), discoveryRelays.size(),
                entity.getRateLimitPerMinute());

        if (!previous.equals(systemRelays)) {
            events.publishEvent(new DefaultRelaysChanged(systemRelays, entity.getDefaultRelaysVersion()));
        }
        return toSettingsData(entity);
    }

    /**
     * Replaces the NIP-65 relay set the support console manages
     * (imani-support-agent#29), refusing the save if the set changed since the
     * caller read it.
     *
     * <p>The rules are stricter than the admin form's because this set is
     * published as every user's kind 10002: {@code wss://} only, no
     * duplicates, at least one write relay, and at most
     * {@value #MAX_RELAY_SET_SIZE} relays.
     *
     * @param expectedVersion the version the caller read
     * @throws IllegalArgumentException naming the first rule the set breaks
     * @throws RelaySetVersionConflictException when the stored version moved
     */
    @Transactional
    public SettingsData updateDefaultRelaySet(List<DefaultRelay> relays, long expectedVersion) {
        List<DefaultRelay> set = validateRelaySet(relays);
        SettingsEntity entity = loadSettings();
        if (entity.getDefaultRelaysVersion() != expectedVersion) {
            throw new RelaySetVersionConflictException(expectedVersion, entity.getDefaultRelaysVersion());
        }
        List<String> urls = set.stream().map(DefaultRelay::url).toList();
        Map<String, RelayMarker> markers = new LinkedHashMap<>();
        set.forEach(r -> markers.put(r.url(), r.marker()));
        entity.setDefaultRelaysJson(serializeRelays(urls));
        entity.setDefaultRelayMarkersJson(serializeMarkers(markers));
        entity.setDefaultRelaysVersion(expectedVersion + 1);
        entity = settingsRepository.save(entity);

        log.info("default_relay_set_updated version={} relays={} write_relays={}", entity.getDefaultRelaysVersion(),
                urls.size(), set.stream().filter(r -> r.marker().writes()).count());
        events.publishEvent(new DefaultRelaysChanged(urls, entity.getDefaultRelaysVersion()));
        return toSettingsData(entity);
    }

    static List<DefaultRelay> validateRelaySet(List<DefaultRelay> relays) {
        if (relays == null || relays.isEmpty()) {
            throw new IllegalArgumentException("The relay set needs at least one relay");
        }
        if (relays.size() > MAX_RELAY_SET_SIZE) {
            throw new IllegalArgumentException("The relay set holds at most " + MAX_RELAY_SET_SIZE + " relays");
        }
        Set<String> seen = new HashSet<>();
        List<DefaultRelay> out = new ArrayList<>();
        for (DefaultRelay relay : relays) {
            if (relay == null || relay.url() == null || relay.marker() == null) {
                throw new IllegalArgumentException("Every relay needs a URL and a marker");
            }
            String url = relay.url().trim();
            while (url.endsWith("/")) {
                url = url.substring(0, url.length() - 1);
            }
            if (!SECURE_RELAY_URL.matcher(url).matches()) {
                throw new IllegalArgumentException("Relay URL must start with wss://: " + url);
            }
            if (!seen.add(url.toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Relay listed twice: " + url);
            }
            out.add(new DefaultRelay(url, relay.marker()));
        }
        if (out.stream().noneMatch(r -> r.marker().writes())) {
            throw new IllegalArgumentException("The relay set needs at least one write relay");
        }
        return List.copyOf(out);
    }

    private SettingsEntity loadSettings() {
        return settingsRepository.findById(SettingsEntity.SINGLETON_ID)
                .orElseThrow(SettingsNotFoundException::new);
    }

    private SettingsData toSettingsData(SettingsEntity entity) {
        return SettingsData.builder()
                .blossomUrl(entity.getBlossomUrl())
                .defaultRelays(deserializeRelays(entity.getDefaultRelaysJson()))
                .defaultRelayMarkers(deserializeMarkers(entity.getDefaultRelayMarkersJson()))
                .defaultRelaysVersion(entity.getDefaultRelaysVersion())
                .discoveryRelays(deserializeRelays(entity.getDiscoveryRelaysJson()))
                .rateLimitPerMinute(entity.getRateLimitPerMinute())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    /**
     * Trims each entry, drops blanks left by stray newlines in a textarea, and
     * collapses duplicates while keeping the order the operator typed.
     *
     * @throws IllegalArgumentException naming the first URL whose scheme is not
     *                                  {@code ws://} or {@code wss://}
     */
    private List<String> normalizeRelays(List<String> relays) {
        if (relays == null) {
            return List.of();
        }

        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String relay : relays) {
            if (relay == null || relay.isBlank()) {
                continue;
            }
            String url = relay.trim();
            if (!RELAY_URL.matcher(url).matches()) {
                throw new IllegalArgumentException("Relay URL must start with ws:// or wss://: " + url);
            }
            normalized.add(url);
        }
        return List.copyOf(normalized);
    }

    private String serializeRelays(List<String> relays) {
        if (relays.isEmpty()) {
            return EMPTY_RELAYS_JSON;
        }
        try {
            return objectMapper.writeValueAsString(relays);
        } catch (JsonProcessingException e) {
            log.warn("settings_relay_serialize_failed relay_count={} error={}", relays.size(), e.getMessage());
            return EMPTY_RELAYS_JSON;
        }
    }

    private List<String> deserializeRelays(String relaysJson) {
        if (relaysJson == null || relaysJson.isBlank() || EMPTY_RELAYS_JSON.equals(relaysJson)) {
            return List.of();
        }
        try {
            return objectMapper.readValue(relaysJson, new TypeReference<List<String>>() {});
        } catch (JsonProcessingException e) {
            log.warn("settings_relay_parse_failed relays_json={} error={}", relaysJson, e.getMessage());
            return List.of();
        }
    }

    private String serializeMarkers(Map<String, RelayMarker> markers) {
        try {
            return objectMapper.writeValueAsString(markers);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Relay markers could not be serialised: " + e.getMessage(), e);
        }
    }

    private Map<String, RelayMarker> deserializeMarkers(String json) {
        if (json == null || json.isBlank() || EMPTY_MARKERS_JSON.equals(json)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<LinkedHashMap<String, RelayMarker>>() {});
        } catch (JsonProcessingException e) {
            log.warn("settings_relay_markers_parse_failed error={}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * A blank media server means unconfigured, and unconfigured has one
     * representation: null. Storing "" alongside null would give it two.
     */
    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
