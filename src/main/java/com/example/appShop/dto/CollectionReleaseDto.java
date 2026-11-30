package com.example.appShop.dto;

/**
 * Результат «выпустить всю коллекцию в продажу» (одна кнопка — один запрос).
 *
 * productsCount — сколько всего товаров привязано к дропу, releasedCount — сколько
 * строк обновил запрос (is_disabled = false и available = true). Один UPDATE задевает
 * и ранее снятые с продажи позиции: «выпустить коллекцию» означает вернуть в продажу
 * весь дроп целиком, а не только то, что и так висело в каталоге.
 */
public record CollectionReleaseDto(
        long collectionId,
        String name,
        long productsCount,
        int releasedCount
) {
}
