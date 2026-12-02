package com.example.appShop.services;

import com.example.appShop.config.AsyncConfig;
import com.example.appShop.config.TelegramProperties;
import com.example.appShop.dto.OrderDto;
import com.example.appShop.events.NewOrderPlaced;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Уведомления администратору в Telegram («новый заказ #123»).
 *
 * Как это работает (простыми словами):
 *  1) OrderService в конце оформления публикует событие NewOrderPlaced;
 *  2) метод-слушатель помечен сразу двумя аннотациями:
 *     - @TransactionalEventListener(AFTER_COMMIT) — сработает ПОСЛЕ успешной записи заказа
 *       в базу (откатился заказ — пустого уведомления не будет);
 *     - @Async — выполняется в отдельном потоке пула "notify-" из AsyncConfig, поэтому
 *       ответ покупателю не ждёт ответа Telegram-сервера (обычно 0,3–1,5 с).
 *  3) дальше один POST на https://api.telegram.org/bot<токен>/sendMessage.
 *
 * Telegram не настроен (токена или chat_id нет) — сервис молчит и не мешает заказу.
 * Telegram недоступен/отдал ошибку — тоже не мешаем: покупатель свой заказ уже получил,
 * а админ увидит его в таблице заказов. Любую ошибку внешнего сервиса мы логируем,
 * но не превращаем в 500 для клиента.
 *
 * Токен никогда не уходит во фронтенд и не попадает в текст ответа API.
 */
@Service
public class TelegramNotificationService {

    private static final Logger log = LoggerFactory.getLogger(TelegramNotificationService.class);
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm").withZone(ZoneId.systemDefault());

    private final TelegramProperties properties;
    private final RestTemplate restTemplate;

    @Autowired
    public TelegramNotificationService(TelegramProperties properties) {
        this(properties, buildRestTemplate(properties));
    }

    /** Отдельный конструктор для тестов: меняем только «сеть», логика остаётся настоящей. */
    TelegramNotificationService(TelegramProperties properties, RestTemplate restTemplate) {
        this.properties = properties;
        this.restTemplate = restTemplate;
    }

    /**
     * Таймаут обязателен: без него «зависший» Telegram удерживал бы поток фонового пула,
     * а очередь уведомлений встала бы намертво (тот же урок, что и с SMTP).
     */
    private static RestTemplate buildRestTemplate(TelegramProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int timeout = properties.timeoutMsOrDefault();
        factory.setConnectTimeout(timeout);
        factory.setReadTimeout(timeout);
        return new RestTemplate(factory);
    }

    /** Слушатель события «заказ принят»: после commit и в отдельном потоке. */
    @Async(AsyncConfig.NOTIFY_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onNewOrder(NewOrderPlaced event) {
        if (event == null) {
            return;
        }
        notifyNewOrder(event.order());
    }

    /**
     * Отправляет уведомление, если Telegram настроен. Возвращает true, только когда
     * запрос прошёл без ошибки — чтобы это можно было проверить в юнит-тесте.
     */
    public boolean notifyNewOrder(OrderDto order) {
        if (order == null) {
            return false;
        }
        if (!properties.isConfigured()) {
            log.debug("Telegram не настроен (нет TELEGRAM_BOT_TOKEN/TELEGRAM_CHAT_ID) — уведомление о заказе #{} не отправляем",
                    order.id());
            return false;
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("chat_id", properties.chatTarget());
        form.add("text", orderText(order, properties.isHtml()));
        form.add("disable_web_page_preview", "true");
        String parseMode = properties.parseModeOrDefault();
        if (!parseMode.isEmpty()) {
            form.add("parse_mode", parseMode);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        try {
            restTemplate.postForEntity(properties.sendMessageUrl(), new HttpEntity<>(form, headers), String.class);
            log.info("Telegram: уведомление о заказе #{} отправлено администратору", order.id());
            return true;
        } catch (RestClientException e) {
            // Заказ уже создан и принят — ошибка мессенджера не повод сообщать покупателю о проблеме.
            log.error("Telegram: не удалось отправить уведомление о заказе #{}: {}", order.id(), e.getMessage());
            return false;
        }
    }

    /**
     * Текст уведомления: номер заказа, покупатель и телефон, позиции с размерами,
     * промокод и итог в BYN. Метод намеренно статический и не зависит от сети —
     * его проверяют юнит-тесты (форматирование не должно ломаться от «&» в названии,
     * пустого списка товаров или отсутствующего промокода).
     *
     * @param html true — размечаем жирным (<b>…</b>), тогда спецсимволы из данных
     *             пользователя экранируются; false — обычный текст.
     */
    static String orderText(OrderDto order, boolean html) {
        StringBuilder text = new StringBuilder();

        text.append("🛒 ").append(bold(html, "Новый заказ #" + order.id())).append('\n');
        text.append('\n');
        text.append("👤 ").append(bold(html, "Покупатель")).append(": ")
                .append(value(html, order.nameOfUser())).append('\n');
        text.append("📞 ").append(bold(html, "Телефон")).append(": ")
                .append(value(html, order.phoneNumber())).append('\n');
        text.append("📦 ").append(bold(html, "Доставка")).append(": ")
                .append(value(html, order.postOffice())).append(" (индекс ")
                .append(value(html, order.postalCode())).append(")\n");
        if (order.customerEmail() != null && !order.customerEmail().isBlank()) {
            text.append("✉️ ").append(bold(html, "E-mail")).append(": ")
                    .append(value(html, order.customerEmail())).append('\n');
        }

        List<OrderDto.Item> items = order.items() == null ? List.of() : order.items();
        text.append('\n');
        text.append(bold(html, "Товары (" + items.size() + "):")).append('\n');
        int position = 1;
        for (OrderDto.Item item : items) {
            text.append(' ').append(position++).append(". ")
                    .append(value(html, item.name())).append(" — размер ").append(value(html, item.size()))
                    .append(" — ").append(money(item.price())).append('\n');
        }

        text.append('\n');
        if (order.promoCode() != null && !order.promoCode().isBlank()) {
            text.append("🎟 ").append(bold(html, "Промокод")).append(": ")
                    .append(value(html, order.promoCode()))
                    .append(" (−").append(order.discountPercent()).append("%)").append('\n');
            text.append("💰 ").append(bold(html, "Итого")).append(": ").append(money(order.total()))
                    .append(" (без скидки ").append(money(order.total() + order.discountAmount())).append(")\n");
        } else {
            text.append("💰 ").append(bold(html, "Итого")).append(": ").append(money(order.total())).append('\n');
        }

        if (order.createdAt() != null) {
            text.append('\n').append("🕒 оформлен ").append(DATE_TIME.format(order.createdAt()));
        }
        return text.toString();
    }

    /** Вариант «обычный текст» (parse-mode=plain) — тот же текст, но без HTML-тегов. */
    static String orderText(OrderDto order) {
        return orderText(order, true);
    }

    private static String bold(boolean html, String text) {
        return html ? "<b>" + escape(true, text) + "</b>" : text;
    }

    /** Данные пользователя: экранируем, иначе «&» или «<» в названии товара сломает разметку. */
    private static String value(boolean html, String raw) {
        if (raw == null || raw.isBlank()) {
            return "—";
        }
        return escape(html, raw);
    }

    private static String escape(boolean html, String raw) {
        if (raw == null) {
            return "";
        }
        if (!html) {
            return raw;
        }
        return raw.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Деньги всегда с двумя знаками и точкой: вид не зависит от локали сервера/джима. */
    private static String money(Number value) {
        return String.format(Locale.US, "%.2f", value == null ? 0.0 : value.doubleValue()) + " BYN";
    }
}
