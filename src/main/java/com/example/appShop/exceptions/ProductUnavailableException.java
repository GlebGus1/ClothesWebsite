package com.example.appShop.exceptions;

import org.springframework.http.HttpStatus;

import java.util.List;

/**
 * Товар, который покупатель положил в корзину, уже нельзя купить: его купили секунду
 * назад, админ снял его с продажи или позиция удалена. Отвечаем 400 Bad Request.
 *
 * Почему отдельный класс, а не обычный InvalidRequestException:
 * фронтенду мало текста ошибки — ему нужно понять, КАКИЕ ИМЕННО позиции из корзины
 * больше не доступны, чтобы подсветить их красным и предложить удалить. Для этого
 * вместе с сообщением наружу отдаём список id (см. ApiExceptionHandler + ApiError).
 *
 * Гонка реальная: футболка в магазине существует в одном экземпляре, и две вкладки
 * (или два покупателя) могут отправить заказ на одну и ту же позицию одновременно.
 * Спасает блокировка строк в БД (см. TShirtRepository.findAllByIdInForUpdate):
 * вторая транзакция ждёт первую, а потом видит available=false и получает эту ошибку.
 */
public class ProductUnavailableException extends ApiException {

    /** Текст, который видит покупатель (фронтенд показывает его как есть). */
    public static final String DEFAULT_MESSAGE =
            "К сожалению, один из выбранных товаров только что купил другой покупатель";

    private final List<Long> productIds;

    public ProductUnavailableException(List<Long> productIds) {
        this(DEFAULT_MESSAGE, productIds);
    }

    public ProductUnavailableException(String message, List<Long> productIds) {
        super(HttpStatus.BAD_REQUEST, message);
        this.productIds = productIds == null ? List.of() : List.copyOf(productIds);
    }

    public List<Long> getProductIds() {
        return productIds;
    }
}
