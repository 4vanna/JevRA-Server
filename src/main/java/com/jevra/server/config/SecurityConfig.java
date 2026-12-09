package com.jevra.server.config;

import com.jevra.server.auth.AuthProperties;
import com.jevra.server.auth.EmailAddresses;
import com.jevra.server.auth.slack.SlackOidcProperties;
import com.jevra.server.standard.StandardProperties;
import com.jevra.server.user.User;
import com.jevra.server.user.UserRepository;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.nimbusds.jose.proc.SecurityContext;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
// API별 역할 제한(@PreAuthorize)을 사용할 수 있게 한다.
@EnableMethodSecurity
@EnableConfigurationProperties({AuthProperties.class, SlackOidcProperties.class, CorsProperties.class, StandardProperties.class})
public class SecurityConfig {

    /** 토큰 없이 호출할 수 있는 경로. /error는 Spring 기본 오류 응답이 401로 바뀌지 않도록 열어 둔다. */
    private static final String[] PUBLIC_PATHS = {
            "/health",
            "/error",
            "/api/v1/auth/signup",
            "/api/v1/auth/login",
            "/api/v1/auth/slack",
            "/api/v1/auth/slack/config",
            "/api/v1/auth/refresh",
            "/api/v1/auth/logout",
            // 브라우저가 여는 앱 딥링크 중계 페이지 (AppLinkController)
            "/auth/slack/callback",
            "/open/**",
    };

    private static final String[] SWAGGER_PATHS = {
            "/swagger-ui.html",
            "/swagger-ui/**",
            "/v3/api-docs",
            "/v3/api-docs/**",
    };

    /**
     * AI 등 내부 서비스 전용 경로({@code /internal/**}).
     * JWT 대신 공유 정적 Bearer 토큰을 사용하므로 JWT 리소스 서버 필터를 거치지 않도록 체인을 분리한다.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain internalSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher("/internal/**")
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }

    /**
     * 배포 환경에서 별도 K8s Secret 없이 Swagger 문서를 보호할 때 사용하는 HTTP Basic Auth 체인.
     * {@code SWAGGER_AUTH_ENABLED=true}일 때만 등록되며 기존 활성 JevRA DB 계정(이메일·비밀번호)으로 인증한다.
     */
    @Bean
    @Order(2)
    @ConditionalOnProperty(name = "jevra.swagger.auth-enabled", havingValue = "true")
    public SecurityFilterChain swaggerSecurityFilterChain(
            HttpSecurity http,
            UserRepository userRepository,
            @Value("${jevra.swagger.allowed-emails:}") String allowedEmails
    ) throws Exception {
        http
                .securityMatcher(SWAGGER_PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.realmName("JevRA Swagger"))
                .userDetailsService(swaggerUserDetailsService(userRepository, allowedEmails))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated());
        return http.build();
    }

    @Bean
    @Order(3)
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            @Value("${springdoc.api-docs.enabled:false}") boolean apiDocsEnabled,
            @Value("${springdoc.swagger-ui.enabled:false}") boolean swaggerUiEnabled,
            @Value("${jevra.swagger.auth-enabled:false}") boolean swaggerAuthEnabled
    ) throws Exception {
        http
                // 쿠키 세션을 쓰지 않고 Authorization 헤더의 토큰만 쓰므로 CSRF 보호가 필요 없다.
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(form -> form.disable())
                .httpBasic(basic -> basic.disable())
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
                    auth.requestMatchers(PUBLIC_PATHS).permitAll();
                    // 로컬 개발에서 SWAGGER_ENABLED=true(인증 비활성)로 켠 경우에만 문서 경로를 공개한다.
                    if (apiDocsEnabled && !swaggerAuthEnabled) {
                        auth.requestMatchers("/v3/api-docs/**").permitAll();
                    }
                    if (swaggerUiEnabled && !swaggerAuthEnabled) {
                        auth.requestMatchers("/swagger-ui.html", "/swagger-ui/**").permitAll();
                    }
                    auth.anyRequest().authenticated();
                })
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())));
        return http.build();
    }

    private static UserDetailsService swaggerUserDetailsService(UserRepository userRepository, String allowedEmails) {
        Set<String> allowList = Arrays.stream(allowedEmails.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(EmailAddresses::normalize)
                .collect(Collectors.toUnmodifiableSet());

        return username -> {
            if (username == null || username.isBlank()) {
                throw new UsernameNotFoundException("이메일이 비어 있습니다.");
            }
            String normalized = EmailAddresses.normalize(username);
            if (!allowList.isEmpty() && !allowList.contains(normalized)) {
                throw new UsernameNotFoundException("Swagger 접근이 허용되지 않은 계정입니다.");
            }
            User user = userRepository.findByEmail(normalized)
                    .orElseThrow(() -> new UsernameNotFoundException("사용자를 찾을 수 없습니다."));
            if (user.passwordHash() == null || !userRepository.isActive(user.id())) {
                throw new UsernameNotFoundException("비밀번호 로그인을 사용할 수 없는 계정입니다.");
            }
            return org.springframework.security.core.userdetails.User.withUsername(user.email())
                    .password(user.passwordHash())
                    .roles(user.role().name())
                    .build();
        };
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public JwtEncoder jwtEncoder(AuthProperties properties) {
        return new NimbusJwtEncoder(new ImmutableSecret<SecurityContext>(secretKey(properties)));
    }

    /** 우리 서비스가 발급한 Access 토큰만 통과시킨다 (서명, 만료, iss 검사). */
    @Bean
    public JwtDecoder jwtDecoder(AuthProperties properties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(secretKey(properties))
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.issuer()));
        return decoder;
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.allowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        // 쿠키를 쓰지 않으므로 credentials는 허용하지 않는다.
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    /** Access 토큰의 role 클레임(PM, HR, TEAM_LEAD)을 ROLE_PM, ROLE_HR, ROLE_TEAM_LEAD 권한으로 바꾼다. */
    private JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter authorities = new JwtGrantedAuthoritiesConverter();
        authorities.setAuthoritiesClaimName("role");
        authorities.setAuthorityPrefix("ROLE_");

        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(authorities);
        return converter;
    }

    private static SecretKey secretKey(AuthProperties properties) {
        return new SecretKeySpec(properties.jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }
}
