package com.sean.code_review.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;

/**
 * Session-cookie security for a same-origin single page app. The frontend host proxies
 * {@code /api}, {@code /oauth2} and {@code /login} here, so no CORS is needed.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, AppProperties app) throws Exception {
        var success = new SimpleUrlAuthenticationSuccessHandler(app.publicUrl() + "/dashboard");
        success.setAlwaysUseDefaultTargetUrl(true);

        http
                // spa(): token in a readable XSRF-TOKEN cookie, echoed back in the X-XSRF-TOKEN header
                .csrf(csrf -> csrf.spa().ignoringRequestMatchers("/api/webhooks/**"))
                .authorizeHttpRequests(auth -> auth
                        // webhooks authenticate with an HMAC signature, not a session
                        .requestMatchers("/api/webhooks/**", "/actuator/health/**", "/error").permitAll()
                        .requestMatchers("/oauth2/**", "/login/**").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                // API callers get a 401 instead of a redirect to GitHub
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .oauth2Login(oauth2 -> oauth2
                        .successHandler(success)
                        .failureHandler(new SimpleUrlAuthenticationFailureHandler(app.publicUrl() + "/?error=login")))
                .logout(logout -> logout
                        .logoutUrl("/api/auth/logout")
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT)));
        return http.build();
    }
}
