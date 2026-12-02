package com.example.appShop.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки уведомлений администратору в Telegram (префикс "app.telegram").
 *
 * Как получить значения (пошагово):
 *  1) в Telegram написать боту @BotFather команду /newbot — получите TELEGRAM_BOT_TOKEN;
 *  2) написать своему новому боту любое сообщение (бот не может писать первым в новый чат);
 *  3) открыть в браузере https://api.telegram.org/bot<ТОКЕН>/getUpdates — в ответе будет
 *     "chat":{"id":123456789} — это и есть TELEGRAM_CHAT_ID (для группы id отрицательный).
 *
 * Если токен или адрес получателя не заданы — сервис «молчит» (isConfigured()=false):
 * заказы создаются как раньше, просто админ не получает уведомлений. Именно поэтому
 * локальная разработка, CI и тесты не требуют доступа к Telegram.
 */
@ConfigurationProperties(prefix = "app.telegram")
public record TelegramProperties(
        /** Токен бота вида "123456789:AA...". Секрет: хранится в secrets.properties/ENV. */
        String botToken,
        /** Числовой id чата (личного или группового, для группы — отрицательный). */
        String chatId,
        /** Альтернатива id: публичный username вида "@shop_owner". */
        String chatUsername,
        /** false — выключить уведомления, не удаляя настроенный токен. */
        Boolean enabled,
        /** HTML (жирный шрифт, списки) или PLAIN (обычный текст). */
        String parseMode,
        /** Таймаут обращения к api.telegram.org, мс. Без него «зависший» Telegram тормозил бы очередь. */
        Integer timeoutMs
) {

    private static final int DEFAULT_TIMEOUT_MS = 5000;

    /** Отправлять можно только когда есть чем (токен) и куда (chat id или username). */
    public boolean isConfigured() {
        return isEnabledOrDefault() && hasText(botToken) && (hasText(chatId) || hasText(chatUsername));
    }

    public boolean isEnabledOrDefault() {
        return enabled == null || enabled;
    }

    /** Кому отправляем: приоритет у числового id — он однозначен. */
    public String chatTarget() {
        return hasText(chatId) ? chatId.trim() : chatUsername.trim();
    }

    /**
     * Ключ sendMessage принимает "HTML"/"Markdown"/"MarkdownV2", а отсутствие разметки —
     * это пустая строка (не слово "PLAIN"): иначе Telegram ругается на неизвестный parse_mode.
     */
    public String parseModeOrDefault() {
        if (!hasText(parseMode) || "plain".equalsIgnoreCase(parseMode.trim())) {
            return "";
        }
        String mode = parseMode.trim();
        return "html".equalsIgnoreCase(mode) ? "HTML" : mode;
    }

    public boolean isHtml() {
        return "HTML".equals(parseModeOrDefault());
    }

    public int timeoutMsOrDefault() {
        return timeoutMs == null || timeoutMs < 500 ? DEFAULT_TIMEOUT_MS : timeoutMs;
    }

    public String sendMessageUrl() {
        return "https://api.telegram.org/bot" + botToken.trim() + "/sendMessage";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
