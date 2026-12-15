package xyz.tcheeric.bottin.api.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import xyz.tcheeric.bottin.api.config.SecurityConfig;
import xyz.tcheeric.bottin.service.Nip05RecordService;

import java.util.List;
import java.util.Optional;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Item 16: {@code /.well-known/imani-handle.json} is public and serves the claim and handover chain.
 */
@WebMvcTest(HandleProofController.class)
@Import(SecurityConfig.class)
class HandleProofControllerTest {

    private static final String PUBKEY = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798";

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private Nip05RecordService nip05RecordService;

    @Test
    void servesClaimAndChainWithoutCredentials() throws Exception {
        when(nip05RecordService.findHandleProof("alice@example.com")).thenReturn(Optional.of(
                new Nip05RecordService.HandleProof("alice@example.com", PUBKEY, "{\"id\":\"c\"}",
                        List.of("{\"id\":\"h1\"}", "{\"id\":\"h2\"}"))));

        mockMvc.perform(get("/.well-known/imani-handle.json").param("name", "alice").header("Host", "example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pubkey", is(PUBKEY)))
                .andExpect(jsonPath("$.claim.id", is("c")))
                .andExpect(jsonPath("$.handovers", hasSize(2)))
                .andExpect(jsonPath("$.handovers[1].id", is("h2")));
    }

    @Test
    void grandfatheredHandleAnswersNullClaim() throws Exception {
        when(nip05RecordService.findHandleProof("bob@example.com")).thenReturn(Optional.of(
                new Nip05RecordService.HandleProof("bob@example.com", PUBKEY, null, List.of())));

        mockMvc.perform(get("/.well-known/imani-handle.json").param("name", "bob").header("Host", "example.com"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.claim").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void unknownHandleIs404() throws Exception {
        when(nip05RecordService.findHandleProof("nobody@example.com")).thenReturn(Optional.empty());

        mockMvc.perform(get("/.well-known/imani-handle.json").param("name", "nobody").header("Host", "example.com"))
                .andExpect(status().isNotFound());
    }
}
