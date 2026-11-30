package com.example.appShop.services;

import org.springframework.data.domain.Sort;

/**
 * Разрешённые варианты сортировки каталога. Клиент отправляет короткую строку
 * (sort=price_desc), а мы сами решаем, какое поле реально можно сортировать —
 * так нельзя «проткнуть» сортировку по произвольной колонке.
 *
 * Вариант COLLECTIONS_FIRST решает задачу «дроп важнее новинки»: товары с привязанной
 * коллекцией идут первыми (сортировка по collection.id DESC — NULL в MySQL и H2
 * считаются наименьшим значением, поэтому товары «без полки» оказываются в хвосте),
 * а внутри одной полки — свежие позиции. Так покупателю не нужно листать каталог,
 * чтобы увидеть новый дроп.
 */
public enum TShirtSort {

    NEWEST(Sort.by(Sort.Direction.DESC, "dateOfCreated")),
    OLDEST(Sort.by(Sort.Direction.ASC, "dateOfCreated")),
    PRICE_ASC(Sort.by(Sort.Direction.ASC, "price")),
    PRICE_DESC(Sort.by(Sort.Direction.DESC, "price")),
    NAME_ASC(Sort.by(Sort.Direction.ASC, "name")),

    /** Сначала товары дропов (по самой свежей полке), внутри дропа — новые.
     * nullsLast() страхует порядок «пустых полок»: MySQL не умеет NULLS LAST синтаксисом,
     * и Hibernate сам подставит CASE-выражение, чтобы товары без коллекции всегда
     * оставались в конце списка. */
    COLLECTIONS_FIRST(Sort.by(
            Sort.Order.desc("collection.id").nullsLast(),
            Sort.Order.desc("dateOfCreated")));

    private final Sort sort;

    TShirtSort(Sort sort) {
        this.sort = sort;
    }

    public Sort toSort() {
        return sort;
    }

    public static TShirtSort from(String raw) {
        if (raw == null || raw.isBlank()) {
            return NEWEST;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            return NEWEST;
        }
    }
}
