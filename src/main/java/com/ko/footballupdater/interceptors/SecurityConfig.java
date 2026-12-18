package com.ko.footballupdater.interceptors;

import jakarta.validation.constraints.NotNull;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @NotNull
    @Value("${dashboard.password}")
    private String dashboardPassword;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .authorizeHttpRequests((authorize) -> authorize
                        // Static assets
                        .requestMatchers("/images/**", "/styles/**", "/webjars/**").permitAll()
                        // API endpoints are protected by the Auth-Secret header interceptor instead
                        .requestMatchers("/api/**").permitAll()
                        // Dashboard pages can upload, generate, edit and delete data, so they require the dashboard login
                        .requestMatchers("/posts", "/posts/**", "/teams", "/teams/**", "/players", "/players/**",
                                "/performance", "/performance/**", "/photo-accounts", "/photo-accounts/**",
                                "/settings", "/settings/**").authenticated()
                        // Phone review links carry a signed, single-use token checked by PhoneReviewViewController
                        .requestMatchers("/review/**").permitAll()
                        .requestMatchers("/facebook/auth").permitAll()
                        .requestMatchers("/tiktok/auth").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/terms-and-privacy.html").permitAll()
                        .anyRequest().authenticated()
                )
                .httpBasic(Customizer.withDefaults())
                .formLogin(Customizer.withDefaults())
                .csrf(csrf -> csrf
                        .ignoringRequestMatchers("/api/**")
                );
        // Add redirect for direct login page attempt

        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService() {
        UserDetails userDetails = User.builder()
                .username("admin")
                .password(passwordEncoder().encode(dashboardPassword))
                .roles("ADMIN")
                .build();

        return new InMemoryUserDetailsManager(userDetails);
    }

}