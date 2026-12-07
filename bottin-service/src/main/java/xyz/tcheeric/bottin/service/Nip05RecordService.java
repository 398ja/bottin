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

import com.fasterxml.jackson.databind.JsonNode;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordHistoryEntity;
import xyz.tcheeric.bottin.persistence.entity.RetiredHandleEntity;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordHistoryRepository;
import xyz.tcheeric.bottin.persistence.repository.RetiredHandleRepository;
import xyz.tcheeric.bottin.service.handle.HandleProofProperties;
import xyz.tcheeric.bottin.service.handle.HandleProofVerifier;
import xyz.tcheeric.bottin.service.handle.HandleSignatureMode;
import xyz.tcheeric.bottin.service.handle.HandoverProperties;
import xyz.tcheeric.bottin.service.handle.SignedEvent;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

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
    private final Nip05RecordHistoryRepository historyRepository;
    private final RetiredHandleRepository retiredHandleRepository;
    private final HandleProofProperties proofProperties;
    private final HandoverProperties handoverProperties;

    /** Writes LOG mode let through that ENFORCE would refuse (item 16 rollout signal). */
    private final AtomicLong proofRefusalsLogged = new AtomicLong();

    private Clock clock = Clock.systemUTC();

    /** For tests: the clock claims, releases and recovery holds are judged against. */
    void setClock(Clock clock) {
        this.clock = clock;
    }

    /** How many writes LOG mode accepted that ENFORCE would have refused. */
    public long getProofRefusalsLogged() {
        return proofRefusalsLogged.get();
    }

    /** Short form of a key for logs: never log a full key or any signature. */
    static String keyPrefix(String pubkey) {
        return pubkey == null ? "null" : pubkey.substring(0, Math.min(8, pubkey.length()));
    }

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
        return create(username, domain, pubkey, relays, null);
    }

    /**
     * Creates a record bound to a claim signed by {@code pubkey} (item 16). Under
     * {@code bottin.records.signature-mode=enforce} a missing or invalid claim, or a retired
     * handle, is refused as if the handle were taken. A valid claim is stored in every mode.
     */
    @Transactional
    public Nip05RecordData create(String username, String domain, String pubkey, List<String> relays,
                                  JsonNode handleClaim) {
        String normalizedUsername = HandleNormalizer.normalizeHandle(username);
        String normalizedDomain = HandleNormalizer.normalizeDomain(domain);

        log.debug("nip05_record_create_attempt username={} domain={} pubkey={}",
                normalizedUsername, normalizedDomain, keyPrefix(pubkey));

        DomainEntity domainEntity = domainRepository.findByName(normalizedDomain)
                .orElseThrow(() -> new DomainNotFoundException(normalizedDomain));

        if (!domainEntity.isVerified()) {
            throw new DomainNotVerifiedException(normalizedDomain);
        }

        if (nip05RecordRepository.existsByUsernameAndDomain(normalizedUsername, domainEntity)) {
            Optional<Nip05RecordData> attached = attachClaimToGrandfathered(normalizedUsername, normalizedDomain,
                    domainEntity, pubkey, handleClaim);
            if (attached.isPresent()) {
                return attached.get();
            }
            throw new Nip05RecordExistsException(normalizedUsername + "@" + normalizedDomain);
        }

        String handle = normalizedUsername + "@" + normalizedDomain;
        String key = pubkey.toLowerCase();
        HandleProofVerifier.Verdict verdict = verifier().checkClaim(handleClaim, handle, key, clock.instant());
        String refusal = retiredHandleRepository.existsById(handle) ? "retired_handle" : verdict.reason();
        if (refusal != null) {
            gate("create", handle, refusal, () -> new Nip05RecordExistsException(handle));
        }

        String relaysJson = serializeRelays(mergeWithDefaults(relays));

        Nip05RecordEntity entity = Nip05RecordEntity.builder()
                .domain(domainEntity)
                .username(normalizedUsername)
                .pubkey(key)
                .relaysJson(relaysJson)
                .claimEvent(verdict.ok() ? verdict.events().get(0).toJson() : null)
                .enabled(true)
                .build();

        entity = nip05RecordRepository.save(entity);
        if (verdict.ok()) {
            appendHistory(entity.getId(), handle, "claim", verdict.events());
        }

        log.info("nip05_record_created id={} nip05={}@{} pubkey={} claim={}",
                entity.getId(), normalizedUsername, normalizedDomain, keyPrefix(key), verdict.ok());

        return entity.toNip05RecordData();
    }

    /**
     * Updates an existing NIP-05 record.
     */
    @Transactional
    public Nip05RecordData update(Long id, String pubkey, List<String> relays, Boolean enabled) {
        return update(id, pubkey, relays, enabled, null, null);
    }

    /**
     * Updates a record (item 16). A new {@code pubkey} needs a handover chain from the stored key;
     * under enforce a missing or broken chain is refused as if the record did not exist. A
     * {@code handleClaim} by the stored key attaches a claim to a grandfathered handle. Relays and
     * {@code enabled} need no proof: taking a handle offline fails closed.
     */
    @Transactional
    public Nip05RecordData update(Long id, String pubkey, List<String> relays, Boolean enabled,
                                  JsonNode handleClaim, List<JsonNode> handover) {
        Nip05RecordEntity entity = nip05RecordRepository.findById(id)
                .orElseThrow(() -> new Nip05RecordNotFoundException(id));

        log.debug("nip05_record_update_attempt id={} nip05={}", id, entity.getNip05());
        String handle = entity.getNip05();
        Instant now = clock.instant();

        if (pubkey != null && !pubkey.equalsIgnoreCase(entity.getPubkey())) {
            String newKey = pubkey.toLowerCase();
            HandleProofVerifier.Verdict verdict = verifier().checkHandovers(handover, handle,
                    entity.getPubkey(), currentRecovery(entity), newKey, now);
            if (!verdict.ok()) {
                gate("repoint", handle, verdict.reason(), () -> new Nip05RecordNotFoundException(id));
            } else {
                appendHistory(id, handle, "handover", verdict.events());
            }
            entity.setPubkey(newKey);
        }

        if (handleClaim != null && !handleClaim.isNull()) {
            HandleProofVerifier.Verdict claim = verifier().checkClaim(handleClaim, handle, entity.getPubkey(), now);
            if (claim.ok()) {
                if (entity.getClaimEvent() == null) {
                    entity.setClaimEvent(claim.events().get(0).toJson());
                }
                appendHistory(id, handle, "claim", claim.events());
            } else {
                log.info("nip05_record_claim_ignored id={} reason={}", id, claim.reason());
            }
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
        delete(id, null);
    }

    /**
     * Deletes a record (item 16). Under enforce it needs a release signed by the current key, and
     * a refusal looks like a missing record. A valid release also retires the handle.
     */
    @Transactional
    public void delete(Long id, JsonNode release) {
        Nip05RecordEntity entity = nip05RecordRepository.findById(id)
                .orElseThrow(() -> new Nip05RecordNotFoundException(id));

        String nip05 = entity.getNip05();
        HandleProofVerifier.Verdict verdict = verifier().checkRelease(release, nip05, entity.getPubkey(),
                clock.instant());
        if (!verdict.ok()) {
            gate("delete", nip05, verdict.reason(), () -> new Nip05RecordNotFoundException(id));
        } else {
            appendHistory(id, nip05, "release", verdict.events());
            if (!retiredHandleRepository.existsById(nip05)) {
                retiredHandleRepository.save(new RetiredHandleEntity(nip05, clock.instant()));
            }
        }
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
     * Item 16 backfill: a create for a handle that already exists, by the record's own key, carrying
     * a valid claim, attaches that claim to a record that has none (a grandfathered handle whose
     * owner signed on their next login). Anything else is still a conflict.
     */
    private Optional<Nip05RecordData> attachClaimToGrandfathered(String username, String domain,
                                                                DomainEntity domainEntity, String pubkey,
                                                                JsonNode handleClaim) {
        if (handleClaim == null || handleClaim.isNull() || pubkey == null) {
            return Optional.empty();
        }
        Optional<Nip05RecordEntity> existing = nip05RecordRepository.findByUsernameAndDomain(username, domainEntity);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        Nip05RecordEntity entity = existing.get();
        if (entity.getClaimEvent() != null || !entity.getPubkey().equalsIgnoreCase(pubkey)) {
            return Optional.empty();
        }
        String handle = username + "@" + domain;
        HandleProofVerifier.Verdict verdict = verifier().checkClaim(handleClaim, handle, entity.getPubkey(),
                clock.instant());
        if (!verdict.ok()) {
            return Optional.empty();
        }
        entity.setClaimEvent(verdict.events().get(0).toJson());
        entity = nip05RecordRepository.save(entity);
        appendHistory(entity.getId(), handle, "claim", verdict.events());
        log.info("nip05_record_claim_attached id={} nip05={}", entity.getId(), handle);
        return Optional.of(entity.toNip05RecordData());
    }

    /** The public proof for a handle: what {@code /.well-known/imani-handle.json} serves. */
    public record HandleProof(String nip05, String pubkey, String claimEvent, List<String> handoverEvents) {
    }

    /**
     * The stored claim and handover chain for an enabled handle. Empty for a disabled or unknown
     * handle, as nostr.json answers it.
     */
    @Transactional(readOnly = true)
    public Optional<HandleProof> findHandleProof(String nip05) {
        return findEnabledEntity(nip05).map(entity -> new HandleProof(entity.getNip05(), entity.getPubkey(),
                entity.getClaimEvent(),
                historyRepository.findByRecordIdOrderByIdAsc(entity.getId()).stream()
                        .filter(h -> "handover".equals(h.getKind()))
                        .map(Nip05RecordHistoryEntity::getEventJson)
                        .toList()));
    }

    private Optional<Nip05RecordEntity> findEnabledEntity(String nip05) {
        String[] parts = HandleNormalizer.normalizeNip05(nip05).split("@");
        if (parts.length != 2) {
            return Optional.empty();
        }
        return nip05RecordRepository.findByUsernameAndDomainName(parts[0], parts[1])
                .filter(Nip05RecordEntity::isEnabled);
    }

    private HandleProofVerifier verifier() {
        return new HandleProofVerifier(proofProperties.getClaimMaxSkew(), handoverProperties.getRecoveryHold());
    }

    /**
     * Applies the signature mode to a write whose proof did not hold: nothing under OFF, a log
     * line and a count under LOG, the refusal under ENFORCE.
     */
    private void gate(String operation, String handle, String reason,
                      java.util.function.Supplier<RuntimeException> refusal) {
        HandleSignatureMode mode = proofProperties.getSignatureMode();
        if (mode == HandleSignatureMode.ENFORCE) {
            log.warn("nip05_record_proof_refused op={} nip05={} reason={}", operation, handle, reason);
            throw refusal.get();
        }
        if (mode == HandleSignatureMode.LOG) {
            proofRefusalsLogged.incrementAndGet();
            log.warn("nip05_record_proof_would_refuse op={} nip05={} reason={}", operation, handle, reason);
        }
    }

    /** The recovery key of the stored key: from the last handover that introduced it, else the claim. */
    private String currentRecovery(Nip05RecordEntity entity) {
        String recovery = null;
        String current = null;
        if (entity.getClaimEvent() != null) {
            SignedEvent claim = parseStored(entity.getClaimEvent());
            if (claim != null) {
                current = claim.pubkey();
                recovery = HandleProofVerifier.recoveryOf(claim);
            }
        }
        for (Nip05RecordHistoryEntity row : historyRepository.findByRecordIdOrderByIdAsc(entity.getId())) {
            if (!"handover".equals(row.getKind())) {
                continue;
            }
            SignedEvent event = parseStored(row.getEventJson());
            JsonNode content = event == null ? null : event.contentJson();
            if (content != null && content.hasNonNull("to")) {
                current = content.get("to").asText();
                recovery = HandleProofVerifier.recoveryOf(event);
            }
        }
        return entity.getPubkey().equals(current) ? recovery : null;
    }

    private SignedEvent parseStored(String json) {
        try {
            return SignedEvent.parse(objectMapper.readTree(json));
        } catch (Exception e) {
            return null;
        }
    }

    private void appendHistory(Long recordId, String handle, String kind, List<SignedEvent> events) {
        List<Nip05RecordHistoryEntity> rows = new ArrayList<>();
        for (SignedEvent event : events) {
            // Cancels are stored as "handover" rows too: they are part of the chain a payer replays.
            rows.add(Nip05RecordHistoryEntity.builder()
                    .recordId(recordId).handle(handle).kind(kind).eventJson(event.toJson())
                    .appliedAt(clock.instant()).build());
        }
        historyRepository.saveAll(rows);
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
