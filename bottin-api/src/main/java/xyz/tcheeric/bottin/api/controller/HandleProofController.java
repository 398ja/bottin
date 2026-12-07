package xyz.tcheeric.bottin.api.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import xyz.tcheeric.bottin.service.Nip05RecordService;

import java.util.concurrent.TimeUnit;

/**
 * {@code GET /.well-known/imani-handle.json?name=} (Custody Phase 3, item 16, K2).
 *
 * <p>Serves the signed proof behind a handle: the claim its genesis key signed and the handover
 * chain, oldest first. A payer replays the chain itself and locks only to a key the chain reaches,
 * so this endpoint can deny a handle but not repoint it. A grandfathered handle answers
 * {@code "claim": null}. nostr.json is unchanged.
 */
@RestController
@RequestMapping("/.well-known")
@RequiredArgsConstructor
@Slf4j
public class HandleProofController {

    private static final int CACHE_MAX_AGE_SECONDS = 60;

    private final Nip05RecordService nip05RecordService;
    private final ObjectMapper objectMapper;

    @Value("${bottin.default-domain:}")
    private String defaultDomain;

    @GetMapping(value = "/imani-handle.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> getHandleProof(
            @RequestParam("name") String name,
            @RequestHeader(value = "Host", required = false) String host) {

        String domain = host != null && !host.isBlank() ? host.split(":")[0].toLowerCase()
                : (defaultDomain == null || defaultDomain.isBlank() ? null : defaultDomain.toLowerCase());
        if (domain == null || name == null || name.isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        return nip05RecordService.findHandleProof(name + "@" + domain)
                .map(proof -> {
                    ObjectNode body = objectMapper.createObjectNode();
                    body.put("nip05", proof.nip05());
                    body.put("pubkey", proof.pubkey());
                    body.set("claim", parse(proof.claimEvent()));
                    ArrayNode handovers = body.putArray("handovers");
                    proof.handoverEvents().forEach(event -> handovers.add(parse(event)));
                    return ResponseEntity.ok()
                            .cacheControl(CacheControl.maxAge(CACHE_MAX_AGE_SECONDS, TimeUnit.SECONDS).cachePublic())
                            .contentType(MediaType.APPLICATION_JSON)
                            .body((JsonNode) body);
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private JsonNode parse(String json) {
        if (json == null) {
            return objectMapper.nullNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("handle_proof_unreadable reason={}", e.getClass().getSimpleName());
            return objectMapper.nullNode();
        }
    }
}
