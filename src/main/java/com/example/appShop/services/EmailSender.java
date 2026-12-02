package com.example.appShop.services;

import com.example.appShop.config.AppMailProperties;
import com.example.appShop.config.AsyncConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * Единственная точка, которая умеет отправлять письма.
 *
 * Ключевой момент для локальной разработки: бин JavaMailSender появляется в контейнере
 * ТОЛЬКО если задан spring.mail.host (автоконфигурация MailSenderAutoConfiguration
 * условием смотрит именно на этот ключ). Мы дополнительно проверяем, что хост непустой,
 * и если письма ходить некуда — честно отвечаем isSmtpConfigured()=false. Вызывающий код
 * (EmailVerificationService) в этом случае печатает PIN-код в лог, поэтому подтвердить
 * регистрацию можно и без почтового сервера.
 *
 * ПОЧЕМУ МЕТОД @Async (это защита от 502 при регистрации):
 *  SMTP-рукопожатие Gmail занимает 3-5 секунд. Отправка письма внутри HTTP-запроса
 *  держит поток Tomcat всё это время, а обратный прокси (nginx) по таймауту обрывает
 *  соединение и возвращает покупателю «502 Bad Gateway» — хотя аккаунт создан успешно.
 *  Аннотация @Async переносит вызов в пул потоков из AsyncConfig: метод сразу возвращает
 *  управление, поэтому /api/auth/register отвечает за десятки миллисекунд, а письмо
 *  уходит в фоновом потоке «mail-1».
 *
 * Важное следствие: @Async-метод НЕ может вернуть результат вызывающему коду, поэтому
 * он возвращает void, а вопрос «ушло ли письмо» решают две вещи — проверка
 * isSmtpConfigured() ДО вызова (чтобы успеть напечатать PIN в лог) и логирование ошибок
 * ВНУТРИ метода (фоновый поток не может бросить исключение в HTTP-поток).
 */
@Service
public class EmailSender {

    private static final Logger log = LoggerFactory.getLogger(EmailSender.class);

    private final ObjectProvider<JavaMailSender> mailSenders;
    private final AppMailProperties mailProperties;
    private final String smtpHost;

    public EmailSender(ObjectProvider<JavaMailSender> mailSenders,
                       AppMailProperties mailProperties,
                       @Value("${spring.mail.host:}") String smtpHost) {
        this.mailSenders = mailSenders;
        this.mailProperties = mailProperties;
        this.smtpHost = smtpHost == null ? "" : smtpHost.trim();
    }

    /**
     * Отвечает СИНХРОННО (дешёвая проверка бина), чтобы вызывающий код мог заранее
     * решить, что делать: печатать PIN в лог или ждать настоящего письма.
     */
    public boolean isSmtpConfigured() {
        return !smtpHost.isEmpty() && mailSenders.getIfAvailable() != null;
    }

    /**
     * Отправляет письмо в фоновом потоке. Результат не возвращается намеренно:
     * регистрацию нельзя ломать из-за зависшего почтового сервера.
     */
    @Async(AsyncConfig.MAIL_EXECUTOR)
    public void send(String to, String subject, String text) {
        JavaMailSender sender = isSmtpConfigured() ? mailSenders.getIfAvailable() : null;
        if (sender == null) {
            log.info("SMTP не настроен (spring.mail.host пуст) — письмо для {} не отправляем", to);
            return;
        }

        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(mailProperties.fromOrDefault());
        message.setTo(to);
        message.setSubject(subject);
        message.setText(text);

        try {
            sender.send(message);
            log.info("Письмо «{}» отправлено на {}", subject, to);
        } catch (MailException e) {
            // Не роняем регистрацию из-за почтового сервера: код всё равно попадёт в лог
            // (его печатает EmailVerificationService, когда SMTP недоступен).
            log.error("Не удалось отправить письмо на {}: {}", to, e.getMessage());
        }
    }
}
