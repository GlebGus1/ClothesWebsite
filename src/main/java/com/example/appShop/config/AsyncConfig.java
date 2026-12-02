package com.example.appShop.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.aop.interceptor.SimpleAsyncUncaughtExceptionHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Фоновые задачи (письма, уведомления в Telegram) отделены от HTTP-потоков Tomcat.
 *
 * Зачем это нужно (простыми словами):
 *  запрос регистрации приходит в поток Tomcat. Если письмо отправлять СИНХРОННО, этот
 *  поток ждёт ответа Gmail 3-5 секунд; обратный прокси (nginx) утомается и рвёт
 *  соединение, а браузер показывает покупателю 502. С @Async поток отдаёт ответ сразу
 *  (десятки миллисекунд), а письмо уходит в отдельном потоке.
 *
 * Почему свои пулы, а не «автоматические»:
 *  - дефолтный SimpleAsyncTaskExecutor в Spring 6 создаёт НОВЫЙ поток на каждую задачу
 *    (без ограничения числа потоков) — всплеск регистраций съел бы память сервера;
 *  - у нашей очереди есть верх (queueCapacity), и переполнение видно в логе как
 *    RejectedExecutionException, а не «тихо» вешает весь сайт;
 *  - два пула по назначению: письма (медленные) и уведомления админу (быстрые), чтобы
 *    очередь писем не задерживала сообщение о новом заказе.
 *
 * Попасть в нужный пул можно по имени: @Async(AsyncConfig.MAIL_EXECUTOR).
 * Если имя не указать, Spring возьмёт дефолтный исполнитель из getAsyncExecutor().
 */
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    /** Имена бинов-исполнителей: их использует @Async("..."). */
    public static final String MAIL_EXECUTOR = "mailTaskExecutor";
    public static final String NOTIFY_EXECUTOR = "notifyTaskExecutor";

    private static final Logger log = LoggerFactory.getLogger(AsyncConfig.class);

    /** Медленные внешние сервисы (SMTP): потоков мало, очередь длинная. */
    @Bean(name = MAIL_EXECUTOR)
    public ThreadPoolTaskExecutor mailTaskExecutor() {
        return pool("mail-", 2, 4, 200);
    }

    /** Короткие уведомления администратору (Telegram). */
    @Bean(name = NOTIFY_EXECUTOR)
    public ThreadPoolTaskExecutor notifyTaskExecutor() {
        return pool("notify-", 1, 3, 100);
    }

    /** Резервный пул для @Async без имени — чтобы Spring не искал «единственный» бин вслепую. */
    @Override
    public Executor getAsyncExecutor() {
        return pool("async-", 2, 4, 100);
    }

    /**
     * Методы @Async, возвращающие void, не могут «вернуть» исключение вызывающему коду:
     * без этого обработчика ошибка фонового потока осталась бы неотслеженной.
     */
    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return new SimpleAsyncUncaughtExceptionHandler();
    }

    private static ThreadPoolTaskExecutor pool(String prefix, int core, int max, int queue) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(core);
        executor.setMaxPoolSize(max);
        executor.setQueueCapacity(queue);
        executor.setThreadNamePrefix(prefix);
        // При остановке приложения задача обязана доработать: письмо не должно обрезаться
        // на середине, а уведомление о заказе — пропадать из-за рестарта.
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(20);
        log.debug("Создан фоновый пул потоков {} (core={}, max={}, queue={})", prefix, core, max, queue);
        return executor;
    }
}
