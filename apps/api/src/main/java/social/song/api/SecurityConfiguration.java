package social.song.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

@Configuration
class SecurityConfiguration {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

    @Bean UserDetailsService userDetailsService(AccountRepository accounts, PreviewAccess access) {
        return email -> accounts.findByEmail(email.strip().toLowerCase(java.util.Locale.ROOT))
                .map(a -> User.withUsername(a.id.toString()).password(a.passwordHash)
                        .disabled(!a.loginEnabled || !access.allows(a.id)).roles("USER").build())
                .orElseThrow(() -> new UsernameNotFoundException("Invalid credentials"));
    }

    @Bean AuthenticationManager authenticationManager(UserDetailsService users, PasswordEncoder passwords) {
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(users);
        provider.setPasswordEncoder(passwords);
        return new ProviderManager(provider);
    }

    @Bean SecurityContextRepository securityContextRepository() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean CookieCsrfTokenRepository csrfTokenRepository(@Value("${song.secure-cookies}") boolean secure) {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.path("/").sameSite("Lax").secure(secure));
        return repository;
    }

    @Bean CookieSerializer cookieSerializer(@Value("${song.secure-cookies}") boolean secure) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName("SONG_SESSION");
        serializer.setCookiePath("/");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(secure);
        serializer.setSameSite("Lax");
        return serializer;
    }

    @Bean SecurityFilterChain security(HttpSecurity http, CookieCsrfTokenRepository csrf,
                                      SecurityContextRepository contexts, PreviewAccess access) throws Exception {
        http
            .securityContext(context -> context.securityContextRepository(contexts).requireExplicitSave(true))
            .requestCache(cache -> cache.requestCache(new NullRequestCache()))
            .addFilterAfter(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res,
                                                          FilterChain chain) throws IOException, ServletException {
                    if (access.restricted()) {
                        // Treat sessions from before the allowlist as anonymous even on public GET endpoints,
                        // including GET /feed?tab=following and viewer-specific response metadata.
                        var auth = SecurityContextHolder.getContext().getAuthentication();
                        if (auth != null && !access.allows(SocialService.viewer(auth))) {
                            SecurityContextHolder.clearContext();
                        }
                    }
                    chain.doFilter(req, res);
                }
            }, SecurityContextHolderFilter.class)
            .csrf(config -> config.csrfTokenRepository(csrf)
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
            .authorizeHttpRequests(auth -> {
                if (access.restricted()) {
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/auth/register").denyAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/logout").permitAll();
                }
                auth
                    .requestMatchers("/error").permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/v1/status", "/api/v1/auth/csrf", "/api/v1/auth/me",
                            "/ws/messages", "/api/v1/feed", "/api/v1/tracks", "/api/v1/passages/search", "/api/v1/users",
                            "/api/v1/users/*", "/api/v1/users/*/posts", "/api/v1/posts/*/comments").permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                    .anyRequest().access((authentication, request) -> {
                        var actor = authentication.get();
                        return new AuthorizationDecision(actor != null && actor.isAuthenticated()
                                && access.allows(SocialService.viewer(actor)));
                    });
            })
            .exceptionHandling(errors -> errors
                    .authenticationEntryPoint((request, response, failure) -> jsonError(response, 401, "Đăng nhập để tiếp tục."))
                    .accessDeniedHandler((request, response, failure) -> jsonError(response, 403, "Phiên xác thực không hợp lệ hoặc bạn không có quyền thực hiện thao tác này.")))
            .formLogin(form -> form.disable())
            .httpBasic(basic -> basic.disable())
            .logout(logout -> logout.disable())
            .headers(Customizer.withDefaults());
        return http.build();
    }

    private static void jsonError(HttpServletResponse response, int status, String message) throws java.io.IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}
