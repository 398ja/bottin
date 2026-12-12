package xyz.tcheeric.bottin.api.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security configuration for Bottin REST API.
 *
 * <p>Two users are provisioned in memory: the admin, who holds both roles, and
 * {@code api}, who holds API access only. They are given separate passwords so a
 * credential issued to a machine caller cannot be replayed as the admin.
 *
 * <p>Defines three security filter chains:
 * <ul>
 *   <li>Public endpoints (no auth): /.well-known/**, /api/v1/verify, swagger-ui</li>
 *   <li>REST API (Basic Auth): /api/**</li>
 *   <li>Admin UI (future): /admin/** with form login</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
@Profile("!e2e")
public class SecurityConfig {

    /**
     * Machine callers (the client UI registering handles, scripts, integrations)
     * authenticate as this user, which holds API access but not admin rights. Its
     * password is configured separately from the admin one so handing it out never
     * hands out the admin credential.
     */
    static final String API_USERNAME = "api";

    /**
     * The support console writes the NIP-65 relay set as this user, which holds
     * that one write and nothing else, so the console never holds the admin
     * credential (imani-support-agent#29).
     */
    static final String CONSOLE_USERNAME = "console";

    @Value("${bottin.console.password:#{T(java.util.UUID).randomUUID().toString()}}")
    private String consolePassword;

    @Value("${bottin.admin.username:admin}")
    private String adminUsername;

    @Value("${bottin.admin.password:#{T(java.util.UUID).randomUUID().toString()}}")
    private String adminPassword;

    @Value("${bottin.api.password:#{T(java.util.UUID).randomUUID().toString()}}")
    private String apiPassword;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(PasswordEncoder passwordEncoder) {
        UserDetails admin = User.builder()
                .username(adminUsername)
                .password(passwordEncoder.encode(adminPassword))
                .roles("ADMIN", "API", "RELAY_SET")
                .build();

        UserDetails apiUser = User.builder()
                .username(API_USERNAME)
                .password(passwordEncoder.encode(apiPassword))
                .roles("API")
                .build();

        UserDetails consoleUser = User.builder()
                .username(CONSOLE_USERNAME)
                .password(passwordEncoder.encode(consolePassword))
                .roles("RELAY_SET")
                .build();

        return new InMemoryUserDetailsManager(admin, apiUser, consoleUser);
    }

    /**
     * Public endpoints - no authentication required.
     * Highest priority (order 1).
     */
    @Bean
    @Order(1)
    public SecurityFilterChain publicFilterChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher(
                        "/.well-known/**",
                        "/api/v1/verify",
                        "/api/v1/profiles/*/reach",
                        "/swagger-ui/**",
                        "/swagger-ui.html",
                        "/v3/api-docs/**",
                        "/actuator/health"
                )
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    /**
     * REST API endpoints - Basic Authentication required.
     * Second priority (order 2).
     */
    @Bean
    @Order(2)
    public SecurityFilterChain apiFilterChain(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/api/**")
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/api/v1/records/**").hasRole("API")
                        .requestMatchers("/api/v1/domains/**").hasRole("API")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/settings/default-relays").hasRole("RELAY_SET")
                        .requestMatchers(HttpMethod.GET, "/api/v1/settings").hasAnyRole("API", "RELAY_SET")
                        .anyRequest().authenticated()
                )
                .httpBasic(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // CORS is handled by the edge proxy (nginx), not Spring. Removing
                // the Spring CORS filter avoids double-setting Access-Control-*
                // headers which browsers reject as "Multiple CORS header not allowed".
                .cors(AbstractHttpConfigurer::disable)
                .build();
    }

    /**
     * Default security for any other requests.
     * Lowest priority (order 3).
     */
    @Bean
    @Order(3)
    public SecurityFilterChain defaultFilterChain(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(auth -> auth
                        .anyRequest().authenticated()
                )
                .httpBasic(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
