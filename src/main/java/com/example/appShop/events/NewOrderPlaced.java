package com.example.appShop.events;

import com.example.appShop.dto.OrderDto;

/**
 * Событие «заказ принят». Публикует его OrderService, слушатели — вне основного сценария:
 * уведомление администратору в Telegram (см. TelegramNotificationService).
 *
 * Зачем событие, а не прямой вызов сервиса из OrderService:
 *  1) Порядок важен. Уведомление должно уйти ПОСЛЕ того, как заказ реально записан в
 *     MySQL. Если заказ не записался (транзакция откатилась), админ не должен увидеть
 *     «новый заказ», которого нет. @TransactionalEventListener(AFTER_COMMIT) гарантирует:
 *     слушатель вызывается только после успешного commit.
 *  2) Развязка. OrderService отвечает за правила магазина, а не за мессенджеры: завтра
 *     к событию можно «подцепить» SMS или e-mail покупателю, не меняя сервис.
 *  3) Порядок слушателя не ломает HTTP-ответ: на публикацию события тратятся микросекунды.
 *
 * Внутри — OrderDto, а не сущность Order: у заказа ленивые связи (tshirts), а фоновый
 * поток слушателя работает без открытой сессии Hibernate — получил бы
 * LazyInitializationException. DTO самодостаточен.
 */
public record NewOrderPlaced(OrderDto order) {
}
