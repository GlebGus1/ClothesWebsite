package com.example.appShop.dto;

/**
 * Позиция для чекбокс-списка «какие товары отнести в дроп» (форма коллекции).
 *
 * Отдельный «тонкий» DTO, а не TShirtDto/ AdminTShirtDto: списку нужны только
 * id и короткая подпись, а полноценная карточка потянула бы за собой массив id
 * картинок и счётчики просмотров — мегабайты JSON ради галочки в чекбоксах.
 *
 * collectionId — «в какой полке товар сейчас»: фронтенд по нему отмечает
 * чекбоксы при правке коллекции, поэтому отдельный запрос «состав коллекции»
 * не нужен.
 */
public record CollectionProductOptionDto(
        long id,
        String name,
        String size,
        Double price,
        boolean available,
        boolean disabled,
        Long collectionId) {
}
