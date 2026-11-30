package com.example.appShop.dto;

import java.time.Instant;

/** Промокод наружу (админка и подтверждение в заказе). Сущность PromoCode в JSON не отдаём. */
public record PromoCodeDto(
        long id,
        String code,
        int discountPercent,
        boolean active,
        Instant expiresAt,
        /** Лимит применений кода. null — безлимитный промокод. */
        Integer maxUses,
        /** Сколько раз код уже применили в заказах (приоритет для «3 / 100» в админке). */
        int usedCount,
        Instant createdAt
) {
}
