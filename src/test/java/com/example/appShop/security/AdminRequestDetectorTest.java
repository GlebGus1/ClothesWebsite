package com.example.appShop.security;

import com.example.appShop.config.JwtProperties;
import com.example.appShop.config.RateLimitProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Кто считается «авторизованным администратором» для лимитчика запросов.
 *
 * Здесь важно проверить не только «админ распознан», но и обратное: чужой токен,
 * просроченный токен, refresh-токен и поддельная подпись НЕ должны давать поблажку.
 * Иначе обход защиты от DDoS был бы возможен одной строчкой в заголовке запроса.
 */
class AdminRequestDetectorTest {

    private static final String SECRET =
            "admin-detector-test-secret-admin-detector-test-secret-0123456789-abcdefghij";
    private static final String OTHER_SECRET =
            "another-server-secret-another-server-secret-0123456789-abcdefghijkl-012345";

    private static JwtProperties props(String secret) {
        return new JwtProperties(secret, Duration.ofMinutes(15), Duration.ofDays(7), "appshop");
    }

    private static JwtTokenProvider provider(String secret) {
        return new JwtTokenProvider(props(secret));
    }

    /** Провайдер с произвольным сроком access-токена: нужен, чтобы получить просроченный токен. */
    private static JwtTokenProvider providerWithAccessTtl(Duration accessTtl) {
        return new JwtTokenProvider(new JwtProperties(SECRET, accessTtl, Duration.ofDays(7), "appshop"));
    }

    private static RateLimitProperties settings(boolean adminExempt) {
        return new RateLimitProperties(true, 80, 5, 300, 1, 10, false, adminExempt);
    }

    private static AdminRequestDetector detector(boolean adminExempt) {
        return new AdminRequestDetector(settings(adminExempt), provider(SECRET));
    }

    private static MockHttpServletRequest bearer(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tshirts");
        if (token != null) {
            request.addHeader("Authorization", "Bearer " + token);
        }
        return request;
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void adminAccessTokenIsExemptFromLimits() {
        String token = provider(SECRET).createAccessToken(new UserPrincipal(9L, "admin@example.com", "hash", true));

        assertThat(detector(true).isAdmin(bearer(token))).isTrue();
    }

    @Test
    void ordinaryUserIsNotExempt() {
        String token = provider(SECRET).createAccessToken(new UserPrincipal(3L, "buyer@example.com", "hash", false));

        assertThat(detector(true).isAdmin(bearer(token))).isFalse();
    }

    @Test
    void guestWithoutTokenIsNotExempt() {
        assertThat(detector(true).isAdmin(bearer(null))).isFalse();
        assertThat(detector(true).isAdmin(bearer("   "))).isFalse();
    }

    @Test
    void tokenSignedByAnotherServerIsNotExempt() {
        // подпись знает только наш сервер: токен «с чужого экземпляра» для нас — гость
        String foreign = provider(OTHER_SECRET).createAccessToken(new UserPrincipal(9L, "admin@example.com", "hash", true));

        assertThat(detector(true).isAdmin(bearer(foreign))).isFalse();
    }

    @Test
    void refreshTokenCannotBeUsedAsAccess() {
        // refresh-токен администратора содержит роль, но в Authorization ему не место:
        // его можно отозвать только по записи в БД, и живёт он неделями
        String refresh = provider(SECRET).createRefreshToken(new UserPrincipal(9L, "admin@example.com", "hash", true));

        assertThat(detector(true).isAdmin(bearer(refresh))).isFalse();
    }

    @Test
    void expiredAdminTokenIsNotExempt() {
        // «админская» подпись есть, а срок вышел → поблажки нет: токен больше не наш
        String expired = providerWithAccessTtl(Duration.ofSeconds(-1))
                .createAccessToken(new UserPrincipal(9L, "admin@example.com", "hash", true));

        assertThat(detector(true).isAdmin(bearer(expired))).isFalse();
    }

    @Test
    void exemptionCanBeSwitchedOffByConfiguration() {
        String token = provider(SECRET).createAccessToken(new UserPrincipal(9L, "admin@example.com", "hash", true));

        // админ-exempt=false: лимиты действуют для всех (например, при отладке самого лимитчика)
        assertThat(detector(false).isAdmin(bearer(token))).isFalse();
    }

    @Test
    void adminAlreadyInSecurityContextIsRecognized() {
        // вариант, когда Spring Security уже разобрал токен до лимитчика
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "admin@example.com", "hash", List.of(new SimpleGrantedAuthority(Roles.ADMIN))));

        assertThat(detector(true).isAdmin(bearer(null))).isTrue();
    }

    @Test
    void userInSecurityContextIsNotRecognizedAsAdmin() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "buyer@example.com", "hash", List.of(new SimpleGrantedAuthority(Roles.USER))));

        assertThat(detector(true).isAdmin(bearer(null))).isFalse();
    }
}
