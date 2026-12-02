package com.example.appShop.dto;

import java.util.List;

/**
 * Ответ проверки «эти позиции корзины ещё можно купить?»
 * (GET /api/tshirts/availability?ids=12,45,78).
 *
 * Наружу отдаём только id (никаких Entity): фронтенду не нужны цены и картинки —
 * они у него уже есть из корзины, а вот список «что ушло» решает, какие карточки
 * подсветить красным и что предложить покупателю удалить.
 *
 * unavailable — пустой список означает «вся корзина ещё жива».
 */
public record ProductAvailabilityDto(
        List<Long> requested,
        List<Long> unavailable
) {

    public static ProductAvailabilityDto of(List<Long> requested, List<Long> unavailable) {
        return new ProductAvailabilityDto(
                requested == null ? List.of() : List.copyOf(requested),
                unavailable == null ? List.of() : List.copyOf(unavailable));
    }
}
