package com.example.appShop.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Единый «формат ошибки» для всего API. Клиенту всегда приходит одна и та же структура,
 * поэтому React может показывать message (или поля ошибок формы) без разбора разных форматов.
 *
 * unavailableProductIds — поле для ошибки «товар уже купили» (400): фронтенд по этим id
 * подсвечивает конкретную позицию в корзине. Для остальных ошибок поля просто нет в JSON
 * (аннотация NON_EMPTY на компоненте — пустой список наружу не улетает).
 */
public record ApiError(
        Instant timestamp,
        int status,
        String error,
        String message,
        String path,
        Map<String, String> fields,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Long> unavailableProductIds
) {

    public static ApiError of(HttpStatusCode status, String message, String path) {
        return new ApiError(Instant.now(), status.value(), reason(status), message, path, Map.of(), List.of());
    }

    public static ApiError of(HttpStatusCode status, String message, String path, Map<String, String> fields) {
        return new ApiError(Instant.now(), status.value(), reason(status), message, path,
                fields == null ? Map.of() : fields, List.of());
    }

    /** Ошибка «позиции больше нет в продаже»: текст + список id для подсветки в корзине. */
    public static ApiError productsUnavailable(HttpStatusCode status, String message, String path, List<Long> ids) {
        return new ApiError(Instant.now(), status.value(), reason(status), message, path, Map.of(),
                ids == null ? List.of() : List.copyOf(ids));
    }

    private static String reason(HttpStatusCode status) {
        return status instanceof HttpStatus known ? known.getReasonPhrase() : status.toString();
    }
}
