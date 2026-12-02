# syntax=docker/dockerfile:1
# ─────────────────────────────────────────────────────────────────────────────
# Бэкенд магазина: Spring Boot 3.1.2 на Java 17 (REST API + JWT).
#
# Сборка в два этапа (multi-stage): в итоговый образ НЕ попадают исходники,
# Maven и локальный репозиторий ~/.m2 — только JRE и один jar. Разница примерно
# в 5 раз по размеру, а значит быстрее деплой и меньше поверхность атаки.
#
# Файлы секрета (secrets.properties) в образ НЕ копируются: их отсекает
# .dockerignore. Все настройки контура приходят переменными окружениями
# (см. docker-compose.yml и DEPLOY.md).
# ─────────────────────────────────────────────────────────────────────────────

# ─── этап 1: сборка jar ──────────────────────────────────────────────────────
FROM maven:3.9-eclipse-temurin-17 AS build

WORKDIR /build

# Сначала копируем ТОЛЬКО pom.xml и скачиваем зависимости. Этот слой пересобирается
# лишь когда изменились зависимости: правка кода переиспользует уже собранный слой,
# и пересборка занимает десятки секунд, а не минуты.
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline

# Исходники добавляем после зависимостей — они меняются чаще всего
COPY src ./src

# Тесты в образе не нужны: их гоняют локально и в CI (mvn test). В контейнере
# сборки важнее скорость и предсказуемость.
RUN mvn -B -ntp clean package -DskipTests

# ─── этап 2: запуск ──────────────────────────────────────────────────────────
FROM eclipse-temurin:17-jre-jammy AS runtime

WORKDIR /app

# curl нужен только для HEALTHCHECK (docker должен видеть, что приложение живо).
# Пользователь без root и без home-каталога: процесс приложения не сможет ничего
# писать вне /app и не сможет ставить пакеты.
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd -r -u 10001 -d /app -s /usr/sbin/nologin shop

COPY --from=build --chown=shop:shop /build/target/*.jar /app/app.jar

USER shop

EXPOSE 8080

# MaxRAMPercentage: объём кучи считают от лимита контейнера (mem_limit в compose),
# а не от памяти хоста — иначе JVM на маленьком VPS начнёт есть swap.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC -Dfile.encoding=UTF-8"

# Публичный GET-эндпоинт каталога: отвечает даже без токена, поэтому подходит
# для проверки «процесс живой и Spring поднялся». start-period большой:
# первое слово — подключение к MySQL и миграция схемы Hibernate.
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=5 \
    CMD curl -fsS http://localhost:8080/api/tshirts/sizes > /dev/null || exit 1

# ENV + sh, а не жёсткий ENTRYPOINT: можно добавить аргументы при запуске
# (например, -Dspring.profiles.active=prod) без пересборки образа.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
