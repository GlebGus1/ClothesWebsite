package com.example.appShop.services;

import com.example.appShop.config.TelegramProperties;
import com.example.appShop.dto.OrderDto;
import com.example.appShop.entities.Order;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Уведомление администратору о новом заказе.
 *
 * Проверяем два важных обещания:
 *  1) текст уведомления содержит всё, что нужно смене: номер заказа, покупателя,
 *     телефон, позиции с размерами, промокод и сумму в BYN;
 *  2) Telegram НЕ может сломать заказ — ни когда он не настроен, ни когда он «упал».
 *
 * Сеть подменяем моком RestTemplate: тест не ходит в api.telegram.org (иначе он
 * зависал бы и требовал секрета).
 */
class TelegramNotificationServiceTest {

    private static TelegramProperties configured(String parseMode) {
        return new TelegramProperties("123456:AA-test-token", "-100987654321", null, true, parseMode, 5000);
    }

    private static TelegramProperties notConfigured() {
        return new TelegramProperties("", "", null, true, "HTML", 5000);
    }

    private static OrderDto order(String promoCode, int discountPercent, double discountAmount, double total) {
        return new OrderDto(
                145, Order.OrderStatus.PROCESSING,
                "Иван Петров", "Отделение 12", "220000", "+375291234567",
                Instant.parse("2025-11-27T08:31:00Z"), 7L, "buyer@example.com",
                promoCode, discountPercent, discountAmount, total,
                List.of(
                        new OrderDto.Item(1L, "Футболка «Black»", "M", 45.0, null, false),
                        new OrderDto.Item(2L, "Футболка & Whites <test>", null, 30.5, null, false)));
    }

    private static TelegramNotificationService service(TelegramProperties properties, RestTemplate restTemplate) {
        return new TelegramNotificationService(properties, restTemplate);
    }

    // ─── текст уведомления ────────────────────────────────────────────────────

    @Test
    void messageContainsEverythingTheShopNeeds() {
        String text = TelegramNotificationService.orderText(order("SALE10", 10, 7.55, 67.95), true);

        assertThat(text)
                .contains("Новый заказ #145")
                .contains("Иван Петров")
                .contains("+375291234567")
                .contains("Отделение 12")
                .contains("220000")
                .contains("Футболка «Black» — размер M — 45.00 BYN")
                .contains("размер —")                      // у позиции нет размера — не пустая строка
                .contains("SALE10")
                .contains("(−10%)")
                .contains("67.95 BYN")
                .contains("75.50 BYN");                    // «без скидки» посчитана из итога
        assertThat(text).contains("Товары (2):");
    }

    @Test
    void htmlTagsAreUsedOnlyWhenParseModeIsHtml() {
        OrderDto withoutPromo = order(null, 0, 0, 75.50);

        assertThat(TelegramNotificationService.orderText(withoutPromo, true)).contains("<b>");
        assertThat(TelegramNotificationService.orderText(withoutPromo, false)).doesNotContain("<b>");
        // промокода нет — и строчки про промокод в уведомлении быть не должно
        assertThat(TelegramNotificationService.orderText(withoutPromo, false)).doesNotContain("Промокод");
    }

    @Test
    void specialCharactersInTheNameCannotBreakTelegramMarkup() {
        // «&» и «<» приходят из названия товара или имени покупателя: без экранирования
        // Telegram отказался бы понимать сообщение (parse error) и уведомление пропало бы
        String text = TelegramNotificationService.orderText(order(null, 0, 0, 10.0), true);

        assertThat(text).contains("&amp;").contains("&lt;test&gt;").doesNotContain("<test>");
    }

    @Test
    void moneyIsAlwaysFormattedWithTwoDigitsAndDot() {
        String text = TelegramNotificationService.orderText(order(null, 0, 0, 1), true);

        // цена и итог не зависят от локали сервера: «1 BYN» превращается в «1.00 BYN»
        assertThat(text).contains("1.00 BYN").contains("45.00 BYN").contains("30.50 BYN");
    }

    // ─── отправка ─────────────────────────────────────────────────────────────

    @Test
    void sendsChatIdAndTextToTelegramApi() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"ok\":true}"));

        boolean sent = service(configured("HTML"), restTemplate).notifyNewOrder(order("SALE10", 10, 7.55, 67.95));

        assertThat(sent).isTrue();
        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<HttpEntity> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).postForEntity(url.capture(), entity.capture(), eq(String.class));

        assertThat(url.getValue()).isEqualTo("https://api.telegram.org/bot123456:AA-test-token/sendMessage");
        MultiValueMap<String, String> form = formOf(entity.getValue());
        assertThat(form.getFirst("chat_id")).isEqualTo("-100987654321");
        assertThat(String.valueOf(form.getFirst("text"))).contains("Новый заказ #145");
        assertThat(form.getFirst("parse_mode")).isEqualTo("HTML");
    }

    @Test
    void parseModeIsOmittedForPlainText() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"ok\":true}"));

        service(configured("plain"), restTemplate).notifyNewOrder(order(null, 0, 0, 10.0));

        ArgumentCaptor<HttpEntity> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).postForEntity(anyString(), entity.capture(), eq(String.class));
        MultiValueMap<String, String> form = formOf(entity.getValue());
        // у Telegram нет parse_mode=«PLAIN»: вместо него параметр просто не отправляют
        assertThat(form).doesNotContainKey("parse_mode");
    }

    @Test
    void nothingIsSentWhenTelegramIsNotConfigured() {
        RestTemplate restTemplate = mock(RestTemplate.class);

        boolean sent = service(notConfigured(), restTemplate).notifyNewOrder(order(null, 0, 0, 10.0));

        assertThat(sent).isFalse();
        verify(restTemplate, never()).postForEntity(anyString(), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void disabledFlagStaysQuietEvenWithToken() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        TelegramProperties turnedOff = new TelegramProperties("123:AA", "42", null, false, "HTML", 5000);

        assertThat(service(turnedOff, restTemplate).notifyNewOrder(order(null, 0, 0, 10.0))).isFalse();
        verify(restTemplate, never()).postForEntity(anyString(), any(HttpEntity.class), eq(String.class));
    }

    @Test
    void telegramFailureDoesNotBreakTheOrder() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenThrow(new RestClientException("connection timed out"));

        // заказ уже создан и принят: ошибка мессенджера не должна ни во что упирать
        assertThat(service(configured("HTML"), restTemplate).notifyNewOrder(order(null, 0, 0, 10.0))).isFalse();
    }

    @Test
    void usernameIsUsedWhenChatIdIsEmpty() {
        RestTemplate restTemplate = mock(RestTemplate.class);
        when(restTemplate.postForEntity(anyString(), any(HttpEntity.class), eq(String.class)))
                .thenReturn(ResponseEntity.ok("{\"ok\":true}"));
        TelegramProperties byUsername = new TelegramProperties("123:AA", null, "@shop_owner", true, "HTML", 5000);

        assertThat(service(byUsername, restTemplate).notifyNewOrder(order(null, 0, 0, 10.0))).isTrue();

        ArgumentCaptor<HttpEntity> entity = ArgumentCaptor.forClass(HttpEntity.class);
        verify(restTemplate).postForEntity(anyString(), entity.capture(), eq(String.class));
        assertThat(formOf(entity.getValue()).getFirst("chat_id")).isEqualTo("@shop_owner");
    }

    /** Событие без заказа игнорируется молча: Telegram не должен «уронить» фоновый поток. */
    @Test
    void eventWithoutOrderIsIgnoredSilently() {
        RestTemplate restTemplate = mock(RestTemplate.class);

        service(configured("HTML"), restTemplate).onNewOrder(null);

        verify(restTemplate, never()).postForEntity(anyString(), any(HttpEntity.class), eq(String.class));
    }

    /** Разобрать тело обращения к Telegram (application/x-www-form-urlencoded). */
    @SuppressWarnings("unchecked")
    private static MultiValueMap<String, String> formOf(HttpEntity<?> entity) {
        return (MultiValueMap<String, String>) entity.getBody();
    }
}
