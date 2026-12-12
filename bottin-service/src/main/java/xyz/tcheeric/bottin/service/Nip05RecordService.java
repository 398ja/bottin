package xyz.tcheeric.bottin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import xyz.tcheeric.bottin.core.exception.DomainNotFoundException;
import xyz.tcheeric.bottin.core.exception.DomainNotVerifiedException;
import xyz.tcheeric.bottin.core.exception.Nip05RecordExistsException;
import xyz.tcheeric.bottin.core.exception.Nip05RecordNotFoundException;
import xyz.tcheeric.bottin.core.model.Nip05RecordData;
import xyz.tcheeric.bottin.core.nip05.HandleNormalizer;
import xyz.tcheeric.bottin.core.nostr.NostrPublicKeys;
import xyz.tcheeric.bottin.persistence.entity.DomainEntity;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordEntity;
import xyz.tcheeric.bottin.persistence.repository.DomainRepository;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordRepository;

import java.util.List;
import java.util.Optional;

/**
 * Service for managing NIP-05 records.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class Nip05RecordService {

    private static final Pageable FIRST_ONLY = PageRequest.of(0, 1);

    private final Nip05RecordRepository nip05RecordRepository;
    private final DomainRepository domainRepository;
    private final ObjectMapper objectMapper;
    private final Nip05RecordProperties recordProperties;
    private final SettingsService settingsService;

    /**
     * Retrieves all records with pagination.
     */
    @Transactional(readOnly = true)
    public Page<Nip05RecordData> findAll(Pageable pageable) {
        return nip05RecordRepository.findAll(pageable)
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * Retrieves a record by ID.
     */
    @Transactional(readOnly = true)
    public Optional<Nip05RecordData> findById(Long id) {
        return nip05RecordRepository.findById(id)
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * Retrieves a record by NIP-05 identifier. Both parts are trimmed and lowercased first, so
     * {@code "Alice@Example.com "} finds {@code alice@example.com}.
     */
    @Transactional(readOnly = true)
    public Optional<Nip05RecordData> findByNip05(String nip05) {
        String[] parts = HandleNormalizer.normalizeNip05(nip05).split("@");
        if (parts.length != 2) {
            return Optional.empty();
        }
        return nip05RecordRepository.findByUsernameAndDomainName(parts[0], parts[1])
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * Creates a new NIP-05 record. The handle and domain are stored in their canonical form,
     * trimmed and lowercased, whatever form the caller sent.
     */
    @Transactional
    public Nip05RecordData create(String username, String domain, String pubkey, List<String> relays) {
        String normalizedUsername = HandleNormalizer.normalizeHandle(username);
        String normalizedDomain = HandleNormalizer.normalizeDomain(domain);

        log.debug("nip05_record_create_attempt username={} domain={} pubkey={}",
                normalizedUsername, normalizedDomain, pubkey);

        DomainEntity domainEntity = domainRepository.findByName(normalizedDomain)
                .orElseThrow(() -> new DomainNotFoundException(normalizedDomain));

        if (!domainEntity.isVerified()) {
            throw new DomainNotVerifiedException(normalizedDomain);
        }

        if (nip05RecordRepository.existsByUsernameAndDomain(normalizedUsername, domainEntity)) {
            throw new Nip05RecordExistsException(normalizedUsername + "@" + normalizedDomain);
        }

        String relaysJson = serializeRelays(mergeWithDefaults(relays));

        Nip05RecordEntity entity = Nip05RecordEntity.builder()
                .domain(domainEntity)
                .username(normalizedUsername)
                .pubkey(pubkey.toLowerCase())
                .relaysJson(relaysJson)
                .enabled(true)
                .build();

        entity = nip05RecordRepository.save(entity);

        log.info("nip05_record_created id={} nip05={}@{} pubkey={}",
                entity.getId(), normalizedUsername, normalizedDomain, pubkey);

        return entity.toNip05RecordData();
    }

    /**
     * Updates an existing NIP-05 record.
     */
    @Transactional
    public Nip05RecordData update(Long id, String pubkey, List<String> relays, Boolean enabled) {
        Nip05RecordEntity entity = nip05RecordRepository.findById(id)
                .orElseThrow(() -> new Nip05RecordNotFoundException(id));

        log.debug("nip05_record_update_attempt id={} nip05={}", id, entity.getNip05());

        if (pubkey != null) {
            entity.setPubkey(pubkey.toLowerCase());
        }

        if (relays != null) {
            entity.setRelaysJson(serializeRelays(relays));
        }

        if (enabled != null) {
            entity.setEnabled(enabled);
        }

        entity = nip05RecordRepository.save(entity);

        log.info("nip05_record_updated id={} nip05={}", id, entity.getNip05());

        return entity.toNip05RecordData();
    }

    /**
     * Toggles the enabled status of a record.
     */
    @Transactional
    public Nip05RecordData toggleEnabled(Long id) {
        Nip05RecordEntity entity = nip05RecordRepository.findById(id)
                .orElseThrow(() -> new Nip05RecordNotFoundException(id));

        boolean newStatus = !entity.isEnabled();
        entity.setEnabled(newStatus);
        entity = nip05RecordRepository.save(entity);

        log.info("nip05_record_toggled id={} nip05={} enabled={}", id, entity.getNip05(), newStatus);

        return entity.toNip05RecordData();
    }

    /**
     * Deletes a record by ID.
     */
    @Transactional
    public void delete(Long id) {
        Nip05RecordEntity entity = nip05RecordRepository.findById(id)
                .orElseThrow(() -> new Nip05RecordNotFoundException(id));

        String nip05 = entity.getNip05();
        nip05RecordRepository.delete(entity);

        log.info("nip05_record_deleted id={} nip05={}", id, nip05);
    }

    /**
     * The handle a key holds, for reverse NIP-05 resolution (imani-gateway-core#173).
     *
     * <p>The key is canonicalised first (trimmed, lowercased, an npub decoded), as keys are stored
     * lowercase. When the key holds several enabled handles the oldest wins, so the answer does not
     * change when the key claims another one later. A disabled handle is never answered.
     *
     * @throws IllegalArgumentException when {@code pubkey} is not a public key
     */
    @Transactional(readOnly = true)
    public Optional<Nip05RecordData> findByPubkey(String pubkey) {
        String canonical = NostrPublicKeys.toCanonicalHex(pubkey)
                .orElseThrow(() -> new IllegalArgumentException("Not a public key: expected 64 hex characters"));
        return nip05RecordRepository.findEnabledByPubkeyOldestFirst(canonical, FIRST_ONLY).stream()
                .findFirst()
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * Searches records by username.
     */
    @Transactional(readOnly = true)
    public Page<Nip05RecordData> searchByUsername(String username, Pageable pageable) {
        return nip05RecordRepository.findByUsernameContainingIgnoreCase(
                        HandleNormalizer.normalizeHandle(username), pageable)
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * Finds records by domain.
     */
    @Transactional(readOnly = true)
    public Page<Nip05RecordData> findByDomain(String domain, Pageable pageable) {
        return nip05RecordRepository.findByDomainName(HandleNormalizer.normalizeDomain(domain), pageable)
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * Searches records by username within one domain.
     *
     * <p>Distinct from {@link #searchByUsername} because the admin records page
     * searches inside the domain the operator has chosen. Searching across every
     * domain from a page that shows one would return records the operator cannot
     * see in the table they are looking at.
     */
    @Transactional(readOnly = true)
    public Page<Nip05RecordData> searchByUsernameInDomain(String domain, String username, Pageable pageable) {
        return nip05RecordRepository
                .findByDomainNameAndUsernameContaining(HandleNormalizer.normalizeDomain(domain),
                        HandleNormalizer.normalizeHandle(username), pageable)
                .map(Nip05RecordEntity::toNip05RecordData);
    }

    /**
     * The relay hint a new record advertises.
     *
     * <p>Once the support console manages a relay set (imani-support-agent#29)
     * the hint is exactly that set: the caller's relays are dropped, because a
     * client sending another environment's relay is how records came to
     * advertise relays this deployment does not run. Before any set exists the
     * bootstrap {@code bottin.record.default-relays} are merged with the
     * caller's, app relays first. Blank entries are dropped either way, since
     * an empty bootstrap variable binds as {@code [""]} (bottin#61).
     */
    List<String> mergeWithDefaults(List<String> callerRelays) {
        List<String> set = settingsService.find().getDefaultRelays();
        if (!set.isEmpty()) {
            return List.copyOf(set);
        }
        java.util.LinkedHashSet<String> merged = new java.util.LinkedHashSet<>();
        addNonBlank(merged, recordProperties.getDefaultRelays());
        addNonBlank(merged, callerRelays);
        return new java.util.ArrayList<>(merged);
    }

    private static void addNonBlank(java.util.Set<String> into, List<String> relays) {
        if (relays == null) {
            return;
        }
        for (String relay : relays) {
            if (relay != null && !relay.isBlank()) {
                into.add(relay.trim());
            }
        }
    }

    private String serializeRelays(List<String> relays) {
        if (relays == null || relays.isEmpty()) {
            return "[]";
        }
        try {
            return objectMapper.writeValueAsString(relays);
        } catch (JsonProcessingException e) {
            log.warn("nip05_relay_serialize_failed error={}", e.getMessage());
            return "[]";
        }
    }
}
