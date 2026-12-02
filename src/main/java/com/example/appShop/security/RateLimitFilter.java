package com.example.appShop.security;

import com.example.appShop.config.RateLimitProperties;
import com.example.appShop.dto.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Ограничение частоты запросов по IP: 429 Too Many Requests + заголовок Retry-After.
 *
 * Фильтр стоит РАНО — до Spring Security и до контроллеров, то есть до обращения
 * к БД и до дорогого BCrypt. Смысл ровно в этом: дешёвый отказ должен случиться
 * до дорогой работы.
 *
 * Разные корзины (см. InMemoryIpRateLimiter.check):
 *  - /api/auth/login    -> authRequestsPerMinute (по умолчанию 5/мин на IP);
 *  - /api/auth/register -> столько же, но отдельная корзина;
 *  - GET/HEAD к API (каталог, карточки, картинки /api/images/**) -> readRequestsPerMinute
 *    (300/мин): страницу товара браузер тянет десятками параллельных запросов,
 *    и прежние «80 на всё» превращали обычную прокрутку витрины в череду 429;
 *  - остальные /api/**  -> publicRequestsPerMinute (по умолчанию 80/мин на IP).
 *
 * КТО ПОД ЗАЩИТУ НЕ ПОПАДАЕТ:
 *  - авторизованный администратор (см. AdminRequestDetector): смена листает таблицы,
 *    фильтрует заказы и правит товары сотнями запросов — «ботовые» лимиты должны
 *    отсекать чужой трафик, а не свою работу;
 *  - CORS-preflight (OPTIONS), статика SPA, /error, favicon.
 *
 * Зарегистрирован вручную (config/RateLimitConfig) и поставлен в цепочку Spring Security
 * перед всеми остальными фильтрами. Аннотации @Component на нём нет намеренно, а в
 * RateLimitConfig его «контейнерная» регистрация отключена: иначе фильтр отрабатывал бы
 * дважды за запрос (один раз как обычный servlet-фильтр и ещё раз внутри Security).
 */
public class RateLimitFilter extends OncePerRequestFilter {

    static final String LOGIN_PATH = "/api/auth/login";
    static final String REGISTER_PATH = "/api/auth/register";

    private static final String API_PREFIX = "/api/";

    private final InMemoryIpRateLimiter rateLimiter;
    private final ClientIpResolver ipResolver;
    private final RateLimitProperties properties;
    private final ObjectMapper objectMapper;
    private final AdminRequestDetector adminDetector;

    public RateLimitFilter(InMemoryIpRateLimiter rateLimiter,
                           ClientIpResolver ipResolver,
                           RateLimitProperties properties,
                           ObjectMapper objectMapper,
                           AdminRequestDetector adminDetector) {
        this.rateLimiter = rateLimiter;
        this.ipResolver = ipResolver;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.adminDetector = adminDetector;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String method = request.getMethod();
        String path = request.getRequestURI();

        if (isExempt(request, method, path)) {
            filterChain.doFilter(request, response);
            return;
        }

        String clientKey = ipResolver.resolve(request);
        InMemoryIpRateLimiter.Decision decision = decide(method, path, clientKey);

        if (decision.allowed()) {
            filterChain.doFilter(request, response);
            return;
        }

        writeTooManyRequests(request, response, decision);
    }

    /** Выбор корзины лимита: жёсткие — для входа, мягкие — для чтения витрины. */
    private InMemoryIpRateLimiter.Decision decide(String method, String path, String clientKey) {
        if (REGISTER_PATH.equals(path)) {
            return rateLimiter.checkRegistration(clientKey);
        }
        if (LOGIN_PATH.equals(path)) {
            return rateLimiter.checkAuthEndpoint(clientKey);
        }
        if (isReadMethod(method)) {
            return rateLimiter.checkRead(clientKey);
        }
        return rateLimiter.checkPublicApi(clientKey);
    }

    private boolean isExempt(HttpServletRequest request, String method, String path) {
        if (!properties.enabled()) {
            return true;
        }
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true; // preflight не должен «съедать» лимит
        }
        if (path == null || !path.startsWith(API_PREFIX)) {
            return true; // статика SPA, /error, favicon
        }
        // Проверка дешёвая: HMAC-подпись токена, без обращения к БД (AdminRequestDetector).
        return adminDetector.isAdmin(request);
    }

    private boolean isReadMethod(String method) {
        return HttpMethod.GET.matches(method) || HttpMethod.HEAD.matches(method);
    }

    private void writeTooManyRequests(HttpServletRequest request,
                                      HttpServletResponse response,
                                      InMemoryIpRateLimiter.Decision decision) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", String.valueOf(decision.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");

        String message = "Слишком много запросов с этого адреса. "
                + "Повторите попытку через " + decision.retryAfterSeconds() + " сек.";
        objectMapper.writeValue(response.getOutputStream(),
                ApiError.of(HttpStatus.TOO_MANY_REQUESTS, message, request.getRequestURI()));
    }
}
