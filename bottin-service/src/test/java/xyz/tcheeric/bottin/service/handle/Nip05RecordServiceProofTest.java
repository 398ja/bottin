package xyz.tcheeric.bottin.service.handle;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;
import xyz.tcheeric.bottin.core.exception.Nip05RecordExistsException;
import xyz.tcheeric.bottin.core.exception.Nip05RecordNotFoundException;
import xyz.tcheeric.bottin.persistence.entity.DomainEntity;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordEntity;
import xyz.tcheeric.bottin.persistence.entity.RetiredHandleEntity;
import xyz.tcheeric.bottin.persistence.repository.DomainRepository;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordHistoryRepository;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordRepository;
import xyz.tcheeric.bottin.persistence.repository.RetiredHandleRepository;
import xyz.tcheeric.bottin.service.Nip05RecordProperties;
import xyz.tcheeric.bottin.service.Nip05RecordService;

import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Custody Phase 3, item 16 (K2): record writes need a proof signed by the key under
 * {@code bottin.records.signature-mode=enforce}, and every refusal looks like a missing record.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Nip05RecordServiceProofTest {

    private static final String HANDLE = "alice@example.com";
    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final long T = NOW.getEpochSecond();

    @Mock private Nip05RecordRepository recordRepository;
    @Mock private DomainRepository domainRepository;
    @Mock private Nip05RecordHistoryRepository historyRepository;
    @Mock private RetiredHandleRepository retiredHandleRepository;
    @Mock private xyz.tcheeric.bottin.service.SettingsService settingsService;

    private final HandleProofProperties proofProperties = new HandleProofProperties();
    private Nip05RecordService service;
    private DomainEntity domain;
    private final TestKeys alice = TestKeys.random();
    private final TestKeys mallory = TestKeys.random();

    @BeforeEach
    void setUp() throws Exception {
        service = new Nip05RecordService(recordRepository, domainRepository, new ObjectMapper(),
                new Nip05RecordProperties(), settingsService, historyRepository, retiredHandleRepository, proofProperties);
        Method setClock = Nip05RecordService.class.getDeclaredMethod("setClock", Clock.class);
        setClock.setAccessible(true);
        setClock.invoke(service, Clock.fixed(NOW, ZoneOffset.UTC));
        domain = DomainEntity.builder().id(1L).name("example.com").verified(true).build();
        when(domainRepository.findByName("example.com")).thenReturn(Optional.of(domain));
        when(recordRepository.save(any())).thenAnswer(inv -> {
            Nip05RecordEntity e = inv.getArgument(0);
            if (e.getId() == null) {
                e.setId(7L);
            }
            return e;
        });
        when(settingsService.find()).thenReturn(xyz.tcheeric.bottin.core.model.SettingsData.builder().build());
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE);
    }

    private Nip05RecordEntity stored(String pubkey, JsonNode claim) {
        Nip05RecordEntity e = Nip05RecordEntity.builder().id(7L).domain(domain).username("alice")
                .pubkey(pubkey).claimEvent(claim == null ? null : claim.toString()).enabled(true).build();
        when(recordRepository.findById(7L)).thenReturn(Optional.of(e));
        return e;
    }


    @Test
    void acceptsClaimSignedByTheKeyAndStoresIt() {
        JsonNode claim = alice.claim(HANDLE, T, null);

        service.create("alice", "example.com", alice.pubkey, List.of(), claim);

        ArgumentCaptor<Nip05RecordEntity> saved = ArgumentCaptor.forClass(Nip05RecordEntity.class);
        verify(recordRepository).save(saved.capture());
        assertThat(saved.getValue().getClaimEvent()).contains(claim.get("sig").asText());
        verify(historyRepository).saveAll(any());
    }

    @Test
    void refusesClaimSignedByAnotherKey() {
        JsonNode claim = mallory.claim(HANDLE, T, null);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(), claim))
                .isInstanceOf(Nip05RecordExistsException.class);
        verify(recordRepository, never()).save(any());
    }

    @Test
    void refusesClaimNamingAnotherHandle() {
        JsonNode claim = alice.claim("bob@example.com", T, null);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(), claim))
                .isInstanceOf(Nip05RecordExistsException.class);
    }

    @Test
    void refusesStaleClaim() {
        JsonNode claim = alice.claim(HANDLE, T - 11 * 60, null);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(), claim))
                .isInstanceOf(Nip05RecordExistsException.class);
    }

    @Test
    void refusesClaimWhoseIdDoesNotMatchItsFields() {
        ObjectNode claim = (ObjectNode) alice.claim(HANDLE, T, null);
        claim.put("created_at", T + 1);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(), claim))
                .isInstanceOf(Nip05RecordExistsException.class);
    }

    @Test
    void refusesMissingClaim() {
        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of()))
                .isInstanceOf(Nip05RecordExistsException.class);
    }

    @Test
    void refusesReGenesisOfRetiredNameEvenWithValidClaim() {
        when(retiredHandleRepository.existsById(HANDLE)).thenReturn(true);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(),
                alice.claim(HANDLE, T, null)))
                .isInstanceOf(Nip05RecordExistsException.class)
                .hasMessage(new Nip05RecordExistsException(HANDLE).getMessage());
    }


    @Test
    void refusesPutWithoutHandoverAsMissingRecord() {
        stored(alice.pubkey, alice.claim(HANDLE, T, null));

        assertThatThrownBy(() -> service.update(7L, mallory.pubkey, null, null))
                .isInstanceOf(Nip05RecordNotFoundException.class)
                .hasMessage(new Nip05RecordNotFoundException(7L).getMessage());
    }

    @Test
    void refusesHandoverSignedByTheNewKey() {
        stored(alice.pubkey, alice.claim(HANDLE, T, null));
        JsonNode forged = mallory.handover(HANDLE, mallory.pubkey, T);

        assertThatThrownBy(() -> service.update(7L, mallory.pubkey, null, null, null, List.of(forged)))
                .isInstanceOf(Nip05RecordNotFoundException.class);
    }

    @Test
    void acceptsHandoverSignedByTheStoredKey() {
        Nip05RecordEntity entity = stored(alice.pubkey, alice.claim(HANDLE, T, null));
        TestKeys next = TestKeys.random();

        service.update(7L, next.pubkey, null, null, null, List.of(alice.handover(HANDLE, next.pubkey, T)));

        assertThat(entity.getPubkey()).isEqualTo(next.pubkey);
        verify(historyRepository).saveAll(any());
    }

    @Test
    void toggleNeedsNoProof() {
        Nip05RecordEntity entity = stored(alice.pubkey, null);

        service.toggleEnabled(7L);

        assertThat(entity.isEnabled()).isFalse();
    }

    @Test
    void attachesClaimToGrandfatheredHandle() {
        Nip05RecordEntity entity = stored(alice.pubkey, null);

        service.update(7L, null, null, null, alice.claim(HANDLE, T, null), null);

        assertThat(entity.getClaimEvent()).isNotNull();
    }


    @Test
    void refusesDeleteWithoutReleaseAsMissingRecord() {
        stored(alice.pubkey, null);

        assertThatThrownBy(() -> service.delete(7L))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        verify(recordRepository, never()).delete(any());
    }

    @Test
    void releaseByCurrentKeyDeletesAndRetires() {
        stored(alice.pubkey, null);

        service.delete(7L, alice.release(HANDLE, T));

        verify(recordRepository).delete(any());
        ArgumentCaptor<RetiredHandleEntity> retired = ArgumentCaptor.forClass(RetiredHandleEntity.class);
        verify(retiredHandleRepository).save(retired.capture());
        assertThat(retired.getValue().getHandle()).isEqualTo(HANDLE);
    }

    @Test
    void refusesReleaseByAnotherKey() {
        stored(alice.pubkey, null);

        assertThatThrownBy(() -> service.delete(7L, mallory.release(HANDLE, T)))
                .isInstanceOf(Nip05RecordNotFoundException.class);
    }


    @Test
    void logModeAcceptsAndCounts() {
        proofProperties.setSignatureMode(HandleSignatureMode.LOG);

        service.create("alice", "example.com", alice.pubkey, List.of(), mallory.claim(HANDLE, T, null));
        stored(alice.pubkey, null);
        service.update(7L, mallory.pubkey, null, null);

        assertThat(service.getProofRefusalsLogged()).isEqualTo(2);
    }

    @Test
    void offModeAcceptsWithoutCounting() {
        proofProperties.setSignatureMode(HandleSignatureMode.OFF);

        service.create("alice", "example.com", alice.pubkey, List.of());

        assertThat(service.getProofRefusalsLogged()).isZero();
    }

    @Test
    void defaultModeIsOff() {
        assertThat(new HandleProofProperties().getSignatureMode()).isEqualTo(HandleSignatureMode.OFF);
    }


    /* Custody scan: logs truncate keys and never carry an event signature. */
    private ListAppender<ILoggingEvent> appender;
    private Logger logger;

    @BeforeEach
    void attach() {
        logger = (Logger) LoggerFactory.getLogger(Nip05RecordService.class);
        appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(ch.qos.logback.classic.Level.DEBUG);
    }

    @AfterEach
    void detach() {
        logger.detachAppender(appender);
    }

    @Test
    void neverLogsFullKeyOrSignature() {
        proofProperties.setSignatureMode(HandleSignatureMode.LOG);
        JsonNode claim = alice.claim(HANDLE, T, null);
        JsonNode badClaim = mallory.claim(HANDLE, T, null);

        service.create("alice", "example.com", alice.pubkey, List.of(), claim);
        service.create("alice", "example.com", alice.pubkey, List.of(), badClaim);

        String all = String.join("\n", appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList());
        assertThat(all).isNotEmpty();
        assertThat(all).doesNotContain(alice.pubkey).doesNotContain(mallory.pubkey)
                .doesNotContain(claim.get("sig").asText()).doesNotContain(badClaim.get("sig").asText());
    }

    // Backfill: the owner of a grandfathered handle re-sends the create with a claim by the same key.
    @Test
    void createAttachesClaimToGrandfatheredHandleOfTheSameKey() {
        Nip05RecordEntity existing = Nip05RecordEntity.builder().id(7L).domain(domain).username("alice")
                .pubkey(alice.pubkey).enabled(true).build();
        when(recordRepository.existsByUsernameAndDomain("alice", domain)).thenReturn(true);
        when(recordRepository.findByUsernameAndDomain("alice", domain)).thenReturn(Optional.of(existing));

        service.create("alice", "example.com", alice.pubkey, List.of(), alice.claim(HANDLE, T, null));

        assertThat(existing.getClaimEvent()).isNotNull();
    }

    @Test
    void createForExistingHandleByAnotherKeyIsStillAConflict() {
        Nip05RecordEntity existing = Nip05RecordEntity.builder().id(7L).domain(domain).username("alice")
                .pubkey(alice.pubkey).enabled(true).build();
        when(recordRepository.existsByUsernameAndDomain("alice", domain)).thenReturn(true);
        when(recordRepository.findByUsernameAndDomain("alice", domain)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.create("alice", "example.com", mallory.pubkey, List.of(),
                mallory.claim(HANDLE, T, null))).isInstanceOf(Nip05RecordExistsException.class);
        assertThat(existing.getClaimEvent()).isNull();
    }

    // ---- imani-wallet#815: ENFORCE_NEW migration mode, no recovery key, unique d tags ----

    @Test
    void enforceNewRefusesAnUnsignedNewHandleAsTakenWithNoSave() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of()))
                .isInstanceOf(Nip05RecordExistsException.class)
                .hasMessage(new Nip05RecordExistsException(HANDLE).getMessage());
        verify(recordRepository, never()).save(any());
        verify(historyRepository, never()).saveAll(any());
        assertThat(service.getProofRefusalsLogged()).isZero();
    }

    @Test
    void enforceNewRefusesANewHandleWhoseClaimAnotherKeySigned() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(),
                mallory.claim(HANDLE, T, null)))
                .isInstanceOf(Nip05RecordExistsException.class);
        verify(recordRepository, never()).save(any());
    }

    @Test
    void enforceNewAcceptsANewHandleWithAValidClaimAndStoresIt() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);
        JsonNode claim = alice.claim(HANDLE, T, null);

        service.create("alice", "example.com", alice.pubkey, List.of(), claim);

        ArgumentCaptor<Nip05RecordEntity> saved = ArgumentCaptor.forClass(Nip05RecordEntity.class);
        verify(recordRepository).save(saved.capture());
        assertThat(saved.getValue().getPubkey()).isEqualTo(alice.pubkey);
        assertThat(saved.getValue().getClaimEvent()).contains(claim.get("id").asText());
    }

    @Test
    void enforceNewLetsAnUnclaimedGrandfatheredHandleBeRepointedButCountsIt() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);
        Nip05RecordEntity entity = stored(alice.pubkey, null);

        service.update(7L, mallory.pubkey, null, null);

        assertThat(entity.getPubkey()).isEqualTo(mallory.pubkey);
        assertThat(service.getProofRefusalsLogged()).isEqualTo(1);
    }

    @Test
    void enforceNewRefusesRepointOfAClaimedHandleWithoutHandoverAndLeavesTheKey() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);
        Nip05RecordEntity entity = stored(alice.pubkey, alice.claim(HANDLE, T, null));

        assertThatThrownBy(() -> service.update(7L, mallory.pubkey, null, null))
                .isInstanceOf(Nip05RecordNotFoundException.class)
                .hasMessage(new Nip05RecordNotFoundException(7L).getMessage());
        assertThat(entity.getPubkey()).isEqualTo(alice.pubkey);
        verify(recordRepository, never()).save(any());
    }

    @Test
    void enforceNewRefusesDeleteOfAClaimedHandleWithoutRelease() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);
        stored(alice.pubkey, alice.claim(HANDLE, T, null));

        assertThatThrownBy(() -> service.delete(7L))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        verify(recordRepository, never()).delete(any());
        verify(retiredHandleRepository, never()).save(any());
    }

    @Test
    void enforceNewProtectsAHandleAsSoonAsItsClaimIsBackfilled() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE_NEW);
        Nip05RecordEntity entity = stored(alice.pubkey, null);
        service.update(7L, null, null, null, alice.claim(HANDLE, T, null), null);

        assertThatThrownBy(() -> service.update(7L, mallory.pubkey, null, null))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        assertThat(entity.getPubkey()).isEqualTo(alice.pubkey);
    }

    @Test
    void enforceRefusesRepointOfAnUnclaimedHandleAfterTheCutoff() {
        proofProperties.setSignatureMode(HandleSignatureMode.ENFORCE);
        Nip05RecordEntity entity = stored(alice.pubkey, null);

        assertThatThrownBy(() -> service.update(7L, mallory.pubkey, null, null))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        assertThat(entity.getPubkey()).isEqualTo(alice.pubkey);
    }

    @Test
    void refusesAClaimThatNamesARecoveryKey() {
        JsonNode claim = alice.claim(HANDLE, T, TestKeys.random().pubkey);

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(), claim))
                .isInstanceOf(Nip05RecordExistsException.class);
        verify(recordRepository, never()).save(any());
    }

    @Test
    void refusesAHandoverWithTheOldSharedDTag() {
        Nip05RecordEntity entity = stored(alice.pubkey, alice.claim(HANDLE, T, null));
        TestKeys next = TestKeys.random();

        assertThatThrownBy(() -> service.update(7L, next.pubkey, null, null, null,
                List.of(alice.legacySharedDHandover(HANDLE, next.pubkey, T))))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        assertThat(entity.getPubkey()).isEqualTo(alice.pubkey);
    }

    @Test
    void refusesAReleaseSignedForAnotherHandle() {
        stored(alice.pubkey, alice.claim(HANDLE, T, null));

        assertThatThrownBy(() -> service.delete(7L, alice.release("bob@example.com", T)))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        verify(recordRepository, never()).delete(any());
    }

    @Test
    void refusesAStaleReleaseReplayed() {
        stored(alice.pubkey, alice.claim(HANDLE, T, null));

        assertThatThrownBy(() -> service.delete(7L, alice.release(HANDLE, T - 11 * 60)))
                .isInstanceOf(Nip05RecordNotFoundException.class);
        verify(recordRepository, never()).delete(any());
    }

    @Test
    void refusesAClaimWithATamperedSignature() {
        ObjectNode claim = (ObjectNode) alice.claim(HANDLE, T, null);
        String sig = claim.get("sig").asText();
        claim.put("sig", (sig.charAt(0) == '0' ? "1" : "0") + sig.substring(1));

        assertThatThrownBy(() -> service.create("alice", "example.com", alice.pubkey, List.of(), claim))
                .isInstanceOf(Nip05RecordExistsException.class);
        verify(recordRepository, never()).save(any());
    }
}
