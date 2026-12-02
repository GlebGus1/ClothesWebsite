package com.example.appShop.security;

import com.example.appShop.config.JwtProperties;
import com.example.appShop.config.RateLimitProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Фильтр-«шлюз»: превращает превышение лимита в HTTP 429 + заголовок Retry-After
 * и решает, какие запросы лимитировать вообще нельзя.
 *
 * Тест без БД и без сервера: MockHttpServletRequest/Response + MockFilterChain.
 */
class RateLimitFilterTest {

    /** HS512 требует секрет не короче 64 байт — берём «тестовый» достаточной длины. */
    private static final String SECRET =
            "rate-limit-test-secret-0123456789abcdef-0123456789abcdef-extra-padding-tail";

    /**
     * В приложении в фильтр попадает ObjectMapper от Spring Boot (с модулем JavaTime),
     * поэтому и в тесте регистрируем тот же модуль: иначе ошибка «429» не сериализуется
     * и тест падает не по теме проверки.
     */
    private static ObjectMapper objectMapper() {
        return new ObjectMapper().registerModule(new JavaTimeModule());
    }

    private static JwtTokenProvider tokens() {
        return new JwtTokenProvider(new JwtProperties(SECRET, Duration.ofMinutes(15),
                Duration.ofDays(7), "appshop"));
    }

    private static RateLimitFilter filter(RateLimitProperties properties) {
        InMemoryIpRateLimiter limiter = new InMemoryIpRateLimiter(properties);
        return new RateLimitFilter(limiter, new ClientIpResolver(properties), properties, objectMapper(),
                new AdminRequestDetector(properties, tokens()));
    }

    /** Запросы лимитируем жёстко (1 в минуту), а чтение оставляем «как в бою» (300). */
    private static RateLimitProperties tight(int publicPerMinute, int readPerMinute, int authPerMinute) {
        return new RateLimitProperties(true, publicPerMinute, authPerMinute, readPerMinute, 1, 10, false, true);
    }

    private static MockHttpServletRequest request(String method, String uri, String ip) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        request.setRemoteAddr(ip);
        return request;
    }

    /** Запрос от имени администратора: с валидным access-токеном, в котором роль ADMIN. */
    private static MockHttpServletRequest adminRequest(String method, String uri) {
        String token = tokens().createAccessToken(new UserPrincipal(9L, "admin@example.com", "hash", true));
        MockHttpServletRequest request = request(method, uri, "203.0.113.7");
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    @Test
    void sixthLoginInMinuteGetsTooManyRequests() throws Exception {
        RateLimitFilter filter = filter(tight(80, 300, 5));

        MockHttpServletResponse last = null;
        for (int attempt = 1; attempt <= 6; attempt++) {
            last = new MockHttpServletResponse();
            filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"), last, new MockFilterChain());
        }

        assertThat(last.getStatus()).isEqualTo(429);
        assertThat(last.getHeader("Retry-After")).isNotNull().containsOnlyDigits();
        assertThat(last.getContentAsString()).contains("Слишком много запросов");
    }

    @Test
    void blockedClientIsNotPassedFurtherIntoApplication() throws Exception {
        RateLimitFilter filter = filter(tight(80, 300, 1));
        filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"),
                new MockHttpServletResponse(), new MockFilterChain());

        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"), response, chain);

        // главный смысл защиты: запрос не дошёл ни до BCrypt, ни до БД
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void limitsAreSeparatedForLoginAndRegistration() throws Exception {
        RateLimitFilter filter = filter(tight(80, 300, 1));
        filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"),
                new MockHttpServletResponse(), new MockFilterChain());

        MockHttpServletResponse registerResponse = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/api/auth/register", "203.0.113.7"),
                registerResponse, new MockFilterChain());

        // неудачные попытки входа не должны закрывать возможность зарегистрироваться
        assertThat(registerResponse.getStatus()).isNotEqualTo(429);
    }

    @Test
    void catalogAndImagesHaveRoomyReadLimit() throws Exception {
        // публичные запросы ограничены жёстко (1/мин), а чтение витрины — 300/мин
        RateLimitFilter filter = filter(tight(1, 300, 5));

        // 25 страниц × (1 запрос каталога + 10 картинок) = 275 запросов — живая прокрутка витрины
        for (int page = 0; page < 25; page++) {
            MockHttpServletResponse catalog = new MockHttpServletResponse();
            filter.doFilter(request("GET", "/api/tshirts?page=" + page, "203.0.113.7"), catalog, new MockFilterChain());
            assertThat(catalog.getStatus()).as("страница каталога №" + page).isNotEqualTo(429);

            for (int image = 0; image < 10; image++) {
                MockHttpServletResponse imageResponse = new MockHttpServletResponse();
                filter.doFilter(request("GET", "/api/images/" + (page * 10 + image), "203.0.113.7"),
                        imageResponse, new MockFilterChain());
                // страница каталога тянет десятки картинок: лимит не должен ломать обычную загрузку
                assertThat(imageResponse.getStatus()).as("картинка №" + image).isNotEqualTo(429);
            }
        }
    }

    @Test
    void readLimitIsEnforcedOnlyAfterItsOwnThreshold() throws Exception {
        RateLimitFilter filter = filter(tight(80, 3, 5));

        for (int read = 1; read <= 3; read++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request("GET", "/api/tshirts", "203.0.113.7"), response, new MockFilterChain());
            assertThat(response.getStatus()).as("чтение №" + read).isNotEqualTo(429);
        }

        MockHttpServletResponse blocked = new MockHttpServletResponse();
        filter.doFilter(request("GET", "/api/images/1", "203.0.113.7"), blocked, new MockFilterChain());
        assertThat(blocked.getStatus()).isEqualTo(429);
    }

    @Test
    void authorizedAdministratorIsNotLimitedAtAll() throws Exception {
        // Намеренно «убойные» лимиты: 1 запрос в минуту на всё. Админ с валидным токеном
        // не должен получить 429, листая таблицы админки сотнями запросов.
        RateLimitFilter filter = filter(tight(1, 1, 1));

        for (int hit = 1; hit <= 40; hit++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(adminRequest("GET", "/api/tshirts"), response, new MockFilterChain());
            assertThat(response.getStatus()).as("запрос админа №" + hit).isNotEqualTo(429);

            MockHttpServletResponse write = new MockHttpServletResponse();
            filter.doFilter(adminRequest("POST", "/api/orders"), write, new MockFilterChain());
            assertThat(write.getStatus()).as("изменение данных админом №" + hit).isNotEqualTo(429);
        }
    }

    @Test
    void forgedAdminTokenDoesNotBypassLimits() throws Exception {
        RateLimitFilter filter = filter(tight(80, 300, 1));
        filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"),
                new MockHttpServletResponse(), new MockFilterChain());

        // подделать «Bearer с ролью ADMIN» может любой: без валидной подписи это гость
        MockHttpServletRequest forged = request("POST", "/api/auth/login", "203.0.113.7");
        forged.addHeader("Authorization", "Bearer eyJhbGciOiJIUzUxMiJ9.fake.token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(forged, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(429);
    }

    @Test
    void ordinaryUserTokenKeepsTheLimits() throws Exception {
        RateLimitFilter filter = filter(tight(1, 300, 5));
        String token = tokens().createAccessToken(new UserPrincipal(3L, "user@example.com", "hash", false));

        for (int hit = 1; hit <= 10; hit++) {
            MockHttpServletRequest request = request("POST", "/api/favorites", "203.0.113.7");
            request.addHeader("Authorization", "Bearer " + token);
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request, response, new MockFilterChain());
            if (hit > 1) {
                // «я вошёл в аккаунт» — не повод обходить лимит на запись: это обычный посетитель
                assertThat(response.getStatus()).as("запись №" + hit).isEqualTo(429);
            }
        }
    }

    @Test
    void corsPreflightAndStaticAssetsAreNotLimited() throws Exception {
        RateLimitFilter filter = filter(tight(1, 1, 1));

        MockHttpServletResponse preflight = new MockHttpServletResponse();
        filter.doFilter(request("OPTIONS", "/api/tshirts", "203.0.113.7"), preflight, new MockFilterChain());

        MockHttpServletResponse spa = new MockHttpServletResponse();
        filter.doFilter(request("GET", "/assets/app.js", "203.0.113.7"), spa, new MockFilterChain());

        assertThat(preflight.getStatus()).isNotEqualTo(429);
        assertThat(spa.getStatus()).isNotEqualTo(429);
    }

    @Test
    void spoofedForwardedForIsIgnoredUnlessProxyIsTrusted() throws Exception {
        // trustProxyHeaders=false: злоумышленник не должен обходить лимит, дописав свой IP в заголовок
        RateLimitFilter filter = filter(new RateLimitProperties(true, 80, 1, 300, 1, 10, false, true));
        filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"),
                new MockHttpServletResponse(), new MockFilterChain());

        MockHttpServletRequest spoofed = request("POST", "/api/auth/login", "203.0.113.7");
        spoofed.addHeader("X-Forwarded-For", "91.98.76.54");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(spoofed, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(429);
    }

    @Test
    void forwardedForIsUsedWhenProxyIsTrusted() throws Exception {
        RateLimitFilter filter = filter(new RateLimitProperties(true, 80, 1, 300, 1, 10, true, true));
        filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"),
                new MockHttpServletResponse(), new MockFilterChain());

        // за прокси реальный посетитель — в X-Forwarded-For, и его надо различать
        MockHttpServletRequest visitor = request("POST", "/api/auth/login", "10.0.0.5");
        visitor.addHeader("X-Forwarded-For", "91.98.76.54");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(visitor, response, new MockFilterChain());

        assertThat(response.getStatus()).isNotEqualTo(429);
    }

    @Test
    void disabledFilterLetsEverythingPass() throws Exception {
        RateLimitFilter filter = filter(new RateLimitProperties(false, 1, 1, 1, 1, 10, false, true));

        for (int attempt = 0; attempt < 30; attempt++) {
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(request("POST", "/api/auth/login", "203.0.113.7"), response, new MockFilterChain());
            assertThat(response.getStatus()).isNotEqualTo(429);
        }
    }
}
