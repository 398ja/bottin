package xyz.tcheeric.bottin.client;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import xyz.tcheeric.bottin.client.security.ClientAclResolver;
import xyz.tcheeric.nap.server.AclResolver;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Boots the whole client with NAP enabled, as staging runs it. The test profile turns NAP off, so before
 * this test nothing started the application the way it is deployed, and the nap-spring 0.9.1 bump that
 * removed the default AclResolver reached staging as a crash loop (imani-support-agent#29 deploy).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "nap.enabled=true",
        "nap.external-base-url=http://localhost:8080"
})
class ClientContextStartupTest {

    @Autowired
    private AclResolver aclResolver;

    @Autowired
    @Qualifier("napSessionFilter")
    private FilterRegistrationBean<?> napSessionFilter;

    @Test
    void shouldStartWithNapEnabledUsingTheClientsOwnAclResolver() {
        // The context starting at all is the regression check; the bean must be ours, not an allow-all default.
        assertThat(aclResolver).isInstanceOf(ClientAclResolver.class);
        assertThat(napSessionFilter.isEnabled()).isTrue();
    }
}
