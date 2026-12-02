package com.example.appShop.security;

import com.example.appShop.config.RateLimitProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/**
 * Отвечает на вопрос «этот запрос — от администратора?» БЕЗ обращения к базе.
 *
 * Зачем это нужно именно лимитеру: администратор листает таблицу товаров, фильтрует
 * заказы и перезагружает страницы по 50-100 раз за сессию. Общие лимиты «на IP»
 * придуманы для чужих ботов, а не для своей же смены — админ получал 429 просто
 * работая в админке. Поэтому авторизованного администратора мы из лимитов исключаем.
 *
 * ДВА способа узнать роль (и почему оба):
 *  1) SecurityContextHolder — честный источник правды, НО наш RateLimitFilter стоит
 *     в цепочке РАНО (до JwtAuthenticationFilter), поэтому контекст обычно пуст;
 *  2) заголовок Authorization: Bearer ... — мы сами проверяем подпись токена через
 *     JwtTokenProvider. Это дешёвая операция (HMAC, без обращения в БД), и без неё
 *     «админский» вход в лимитер вообще не работал бы.
 *
 * Почему нельзя доверять «просто заголовку» (без проверки подписи): любой посетитель
 * подставил бы поддельный JWT с ролью ADMIN и полностью обошёл защиту от DDoS.
 * Подпись HS512 знает только сервер — поэтому фальшивый токен остаётся для нас гостем.
 */
@Component
public class AdminRequestDetector {

    private static final String BEARER = "Bearer ";
    private static final Logger log = LoggerFactory.getLogger(AdminRequestDetector.class);

    private final RateLimitProperties properties;
    private final JwtTokenProvider tokenProvider;

    public AdminRequestDetector(RateLimitProperties properties, JwtTokenProvider tokenProvider) {
        this.properties = properties;
        this.tokenProvider = tokenProvider;
    }

    public boolean isAdmin(HttpServletRequest request) {
        if (!properties.adminExempt()) {
            return false;
        }
        return isAdminInContext() || isAdminToken(request);
    }

    /** Первый способ: Spring Security уже разобрал токен (например, фильтр передвинули). */
    private boolean isAdminInContext() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(Roles.ADMIN::equals);
    }

    /** Второй способ: проверяем подпись токена сами (без БД — только HMAC). */
    private boolean isAdminToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER)) {
            return false;
        }
        String token = header.substring(BEARER.length()).trim();
        if (token.isEmpty()) {
            return false;
        }
        try {
            Claims claims = tokenProvider.parseClaims(token);
            // refresh-токен в Authorization — ошибка клиента; права берём только из access
            return tokenProvider.tokenType(claims) == TokenType.ACCESS
                    && tokenProvider.roles(claims).contains(Roles.ADMIN);
        } catch (JwtException | IllegalArgumentException e) {
            // Просроченный/поддельный токен — не повод снимать лимиты: считаем гостем.
            log.debug("Токен в лимитере не разобран: {}", e.getMessage());
            return false;
        }
    }
}
