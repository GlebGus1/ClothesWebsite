# DEPLOY.md — как выложить магазин на сервер: пошаговая инструкция

Всё, что нужно для запуска, описано в этом файле. Команды приведены для Linux
(Ubuntu 22.04 / Debian 12) — на них же стоит 99% VPS. В конце есть раздел
«Частые проблемы» — туда стоит заглянуть, если что-то пошло не так.

---

## 0. Какие файлы за что отвечают

| Файл | Что делает |
|---|---|
| `Dockerfile` | собирает бэкенд: Maven собирает jar, в итоговом образе только Java 17 (JRE) + jar |
| `.dockerignore` | не даёт `secrets.properties`, `target/` и `frontend/node_modules` попасть в образ |
| `frontend/Dockerfile` | собирает React (`npm run build`) и кладёт статику в Nginx |
| `frontend/nginx.conf` | раздаёт статику, отдаёт `index.html` на SPA-маршруты и проксирует `/api` на бэкенд |
| `docker-compose.yml` | поднимает три контейнера: MySQL 8, бэкенд, фронтенд |
| `.env.example` | заготовка настроек: копируется в `.env` (сам `.env` в git не попадает) |

Схема запроса в бою:

```
браузер ──HTTP(S)──> Nginx (порт 80)
                      ├── /            → статика React (index.html, /assets/*)
                      └── /api/...     → backend:8080  (Spring Boot)
                                           └── mysql:3306 (только внутри сети Docker)
```

Наружу открыт **только порт 80**. У MySQL и бэкенда проброшенных портов нет:
подключиться к ним из интернета нельзя.

---

## 1. Что нужно на сервере

- VPS: 1 vCPU, 1.5 ГБ ОЗУ, 20 ГБ диска (для старта хватит и 1 ГБ, но MySQL + JVM
  тогда требуют `mem_limit` — см. шаг 3).
- Docker Engine 24+ и плагин `docker compose` (именно с пробелом, v2).

Проверка:

```bash
docker --version
docker compose version
```

Если Docker не установлен (официальный скрипт, ставит и Engine, и compose-плагин):

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker $USER   # выйти из ssh и зайти заново, чтобы работал без sudo
```

---

## 2. Шаг 1 — положить код на сервер

```bash
sudo mkdir -p /opt/app && cd /opt/app
sudo git clone https://github.com/ВАШ_АДРЕС/ClothesWebsite.git shop
cd shop
```

Если репозиторий уже лежит на сервере:

```bash
cd /opt/app/shop && git pull
```

Проверить, что секретных файлов в репозитории нет (они и не должны попасть):

```bash
git status --short        # .env и secrets.properties должны быть скрыты .gitignore
```

---

## 3. Шаг 2 — настройки: файл `.env`

```bash
cp .env.example .env
nano .env
```

Заполнить **обязательно** (без этих значений `docker compose up` даже не начнётся —
он сам напишет, какую переменную не задал):

| Переменная | Что это | Как получить |
|---|---|---|
| `MYSQL_ROOT_PASSWORD` | root-пароль MySQL | свой длинный пароль |
| `DB_USERNAME` | пользователь, под которым ходит приложение | например `shop` |
| `DB_PASSWORD` | его пароль | свой длинный пароль |
| `JWT_SECRET` | подпись токенов (HS512) | `openssl rand -base64 64` |
| `APP_ADMIN_EMAIL` | e-mail первого администратора | ваш e-mail |
| `APP_ADMIN_PASSWORD` | его пароль | свой пароль (после входа можно сменить в БД) |

`JWT_SECRET` короче 64 символов — подписать токен не получится, и магазин не даст
никому войти. Сгенерировать пароли удобно так:

```bash
openssl rand -base64 64     # JWT_SECRET
openssl rand -hex 24        # пароли MySQL
```

Необязательные блоки (можно заполнить позже):

- `MAIL_*` — почта для PIN-кода регистрации. Если `MAIL_HOST` пустой, письма не
  уходят, а PIN печатается в логе: `docker compose logs backend | grep -i pin`.
  Это нормальный режим для проверки, но для настоящего магазина почту надо настроить
  (Gmail: «пароль приложения», а не пароль от аккаунта).
- `TELEGRAM_*` — уведомления администратору о новых заказах (шаг 8).
- `TURNSTILE_*` — капча при регистрации. Пустые ключи = капча выключена.
- `WEB_PORT` — порт, на котором магазин будет снаружи (по умолчанию `80`).
- `RATE_LIMIT_*` — лимиты частоты запросов (по умолчанию уже разумные).

Важно про `.env`: файл в `.gitignore`, в репозиторий он не попадает. Не храните
пароли в `application.properties` — там только имена переменных
(`${DB_PASSWORD:root}` и т. п.), а значения приходят из `.env`.

---

## 4. Шаг 3 — собрать и запустить контейнеры

```bash
docker compose build          # первый раз 5–15 минут: качаются зависимости Maven и npm
docker compose up -d          # запуск в фоне
docker compose ps             # все три сервиса должны быть "Up (healthy)"
```

Смотрим, как поднялся бэкенд (первое слово — подключение к MySQL и создание схемы):

```bash
docker compose logs -f backend
```

Признаки успеха в логе:

```
Tomcat started on port(s): 8080 (http)
Started AppShopRun in 12.4 seconds
```

`Ctrl+C` останавливает просмотр лога (сам контейнер не останавливается).

Если на сервере 1 ГБ ОЗУ, раскомментируйте в `docker-compose.yml` строку
`mem_limit: 1024m` у сервиса `backend` и выполните `docker compose up -d`:
тогда размер кучи Java считается от лимита контейнера, а не от памяти хоста.

---

## 5. Шаг 4 — быстрая проверка, что всё работает

```bash
curl -I http://localhost/nginx-health                 # Nginx жив: HTTP 200
curl -s http://localhost/api/tshirts/sizes            # каталог отвечает без токена
curl -i -X POST http://localhost/api/auth/login \
     -H 'Content-Type: application/json' \
     -d '{"email":"admin@example.com","password":"ПАРОЛЬ_ИЗ_.env"}'
```

В ответе на вход должны быть `accessToken` и `refreshToken`. Дальше в браузере:

- `http://СЕРВЕР/` — витрина;
- `http://СЕРВЕР/admin/products` — админка (после входа аккаунтом из `.env`).

Проверить лимиты (после 5 попыток входа должен появиться 429 — это защита от перебора):

```bash
for i in $(seq 1 8); do curl -s -o /dev/null -w "%{http_code}\n" \
  -X POST http://localhost/api/auth/login -H 'Content-Type: application/json' \
  -d '{"email":"x@x.io","password":"wrong"}'; done
```

Регистрация с письмом: заведите аккаунт во фронтенде. Если почту не настраивали,
найдите PIN-код в логе и введите его в форме подтверждения:

```bash
docker compose logs backend | grep -i "PIN-код"
```

---

## 6. База данных: схема, резервные копии, перенос

- **Схему создавать не нужно.** `MYSQL_DATABASE` в compose создаёт базу `appshop`,
  а Hibernate (`DB_DDL_AUTO=update`) сам добавляет недостающие таблицы и колонки.
  Существующие таблицы **не удаляются**: `ddl-auto=update` не умеет ничего стирать.
- Кодировка базы — `utf8mb4` (задана в `command` сервиса `mysql`), иначе русские
  названия товаров превратятся в `?????`. Проверить:

  ```bash
  docker compose exec mysql mysql -uroot -p -e "SHOW VARIABLES LIKE 'character_set_server';"
  ```

- **Резервная копия** (кладём в домашний каталог, датированно):

  ```bash
  set -a; source .env; set +a
  docker compose exec -T mysql mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" \
      --single-transaction --default-character-set=utf8mb4 "$DB_NAME" \
      > backup-$(date +%F).sql
  ```

- **Восстановление** из копии:

  ```bash
  set -a; source .env; set +a
  docker compose exec -T mysql mysql -uroot -p"$MYSQL_ROOT_PASSWORD" \
      --default-character-set=utf8mb4 "$DB_NAME" < backup-2025-11-27.sql
  ```

- Автономный бэкап раз в сутки (cron, `crontab -e`):

  ```
  15 3 * * * cd /opt/app/shop && set -a && . ./.env && set +a && docker compose exec -T mysql mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction "$DB_NAME" | gzip > /home/USER/backups/shop-$(date +\%F).sql.gz
  ```

- Данные MySQL живут в томе `mysql-data` — они **переживают** `docker compose down`
  и пересборку образов. Но `docker compose down -v` удаляет том вместе с базой:
  эту команду в бою не запускайте.

---

## 7. HTTPS и домен

Дешевле всего — Caddy перед нашим Nginx: он сам получает и продлевает сертификат
Let's Encrypt.

1. В `.env` поставьте `WEB_PORT=8080` (чтобы Nginx слушал не на 80), затем
   `docker compose up -d frontend`.
2. Установите Caddy: `sudo apt install -y caddy`.
3. `/etc/caddy/Caddyfile`:

   ```
   shop.example.com {
       encode gzip
       reverse_proxy 127.0.0.1:8080
   }
   ```

4. `sudo systemctl reload caddy`, откройте `https://shop.example.com`.

Caddy сам шлёт `X-Forwarded-For` и `X-Forwarded-Proto`, а бэкенд в compose уже
настроен их принимать (`TRUST_PROXY_HEADERS=true`, `server.forward-headers-strategy=native`) —
поэтому лимиты запросов считают реальный адрес посетителя, а не адрес Caddy.

Файрвол: разрешите 80/443 и закройте всё лишнее:

```bash
sudo ufw allow 80/tcp && sudo ufw allow 443/tcp && sudo ufw enable
```

Если API выносите на отдельный домен — добавьте его в `APP_CORS_ALLOWEDORIGINS`
(например `https://api.example.com`). При обычной схеме «фронтенд + /api с одного
адреса» CORS вообще не нужен.

---

## 8. Telegram-уведомления о новых заказах

1. В Telegram откройте **@BotFather**, команда `/newbot`, придумайте имя боту —
   получите токен вида `123456789:AA...`. Это `TELEGRAM_BOT_TOKEN`.
2. Напишите своему боту любое сообщение (бот не может начать чат сам) — иначе
   `getUpdates` вернёт пустой список.
3. Узнайте `chat id`:

   ```bash
   curl -s "https://api.telegram.org/botВАШ_ТОКЕН/getUpdates" | python3 -m json.tool
   ```

   В ответе ищите `"chat":{"id":123456789,...}` — это `TELEGRAM_CHAT_ID`.
   Для группы id отрицательный (например `-1001234567890`): добавьте бота в группу
   и напишите в ней сообщение.
4. Впишите в `.env` и перезапустите бэкенд:

   ```
   TELEGRAM_ENABLED=true
   TELEGRAM_BOT_TOKEN=123456789:AA...
   TELEGRAM_CHAT_ID=123456789
   ```

   ```bash
   docker compose up -d backend
   ```

5. Проверка: оформите тестовый заказ и посмотрите лог:

   ```bash
   docker compose logs backend | grep -i telegram
   ```

   Успех выглядит так: `Telegram: уведомление о заказе #145 отправлено администратору`.

В письме-уведомлении есть номер заказа, имя и телефон покупателя, адрес доставки,
все позиции с размерами и ценами, промокод со скидкой и итог в BYN.

Как это работает и почему это безопасно для заказа: `OrderService` публикует событие
`NewOrderPlaced` **после** коммита транзакции, а `TelegramNotificationService`
обрабатывает его в отдельном потоке. Поэтому: отменённый (не сохранившийся) заказ
админу не придёт, а недоступный Telegram не сломает оформление — ошибка только
пишется в лог (`ERROR ... не удалось отправить уведомление`).

Отключить уведомления, не удаляя токен: `TELEGRAM_ENABLED=false`.

---

## 9. Обновление магазина до новой версии

```bash
cd /opt/app/shop
git pull
docker compose up -d --build      # пересоберёт изменённые образы и перезапустит контейнеры
docker compose ps
```

Схема базы при этом не пострадает: Hibernate добавит новые колонки, старые данные
останутся. Откат — вернуть предыдущую ревизию и пересобрать:

```bash
git checkout ПРЕДЫДУЩИЙ_КОММИТ && docker compose up -d --build
```

---

## 10. Полезные команды

```bash
docker compose ps                        # статус и healthcheck
docker compose logs -f backend           # лог бэкенда в реальном времени
docker compose logs -f frontend          # доступы Nginx (кто и куда заходил)
docker compose restart backend           # перезапуск без пересборки
docker compose exec backend sh           # внутрь контейнера с приложением
docker compose exec mysql mysql -uroot -p appshop   # mysql-клиент (таблицы: SHOW TABLES;)
docker compose down                      # остановить и удалить контейнеры (база в томе остаётся)
docker system prune -f                   # почистить неиспользуемые образы/кэш сборки
```

---

## 11. Частые проблемы

| Симптом | Причина и что делать |
|---|---|
| `429 Too Many Requests` при входе | сработал лимит на `/api/auth/login` (5 попыток в минуту). Подождите минуту; это защита от подбора пароля. Администратор лимитов не имеет (`RATE_LIMIT_ADMIN_EXEMPT=true`) |
| Регистрация отвечает медленно / раньше была `502` | отправка письма теперь асинхронная (`@Async`), запрос возвращается за десятки миллисекунд. Если медленно — смотрите `docker compose logs backend`: обычно это недоступный SMTP (`MAIL_HOST`), проверьте «пароль приложения» |
| `К сожалению, один из выбранных товаров только что купил другой покупатель` | это не ошибка магазина, а защита от двойной продажи: позицию заблокировал другой заказ. Фронтенд подсветит именно эту позицию — её надо убрать и повторить заказ |
| `Access denied for user 'shop'@'%'` | `DB_USERNAME`/`DB_PASSWORD` в `.env` не совпадают с тем, что уже записано в томе. Варианты: поправить `.env`, либо `docker compose down` и пересоздать том (база удалится!), либо `ALTER USER` внутри MySQL |
| `Public Key Retrieval is not allowed` | в MySQL 8 нужен `allowPublicKeyRetrieval=true` — он уже есть в `DB_URL` в `docker-compose.yml`; проверьте, что вы не переопределили `DB_URL` сами |
| В товарах вместо русских букв `?????` | база не в `utf8mb4`: проверьте `command` сервиса `mysql` и `characterEncoding=UTF-8` в `DB_URL` |
| `address already in use` при `up -d` | порт 80 занят (часто nginx на хосте). Поставьте `WEB_PORT=8080` и проксируйте через Caddy/nginx хоста |
| Бэкенд вечно перезапускается | `docker compose logs backend` — обычно не готова база (см. `service_healthy`) или не подходит `JWT_SECRET` (нужно ≥ 64 символов) |
| После обновления браузер показывает старый дизайн | `index.html` отдаётся без кэша, но статика кэшируется на год по хешу в имени. Обновите страницу (Ctrl+F5); если не помогло — проверьте, что `docker compose up -d --build` действительно пересобрал `frontend` |
| Не приходит уведомление в Telegram | смотреть `docker compose logs backend` (ключевое слово telegram). Чаще всего: боту не написали (пустой `getUpdates`), неверный `TELEGRAM_CHAT_ID`, `TELEGRAM_ENABLED=false` |
| `Port 80: ...` недоступен из браузера | файрвол/группы безопасности облака: разрешите 80 и 443 |

---

## 12. Локальный запуск без Docker (для разработки)

```bash
# бэкенд (нужны JDK 17+ и MySQL на localhost:3306, пароли — в secrets.properties)
cp secrets.properties.example secrets.properties
./mvnw spring-boot:run

# фронтенд (в другом терминале)
cd frontend
npm install
npm run dev            # http://localhost:5173, /api сам проксируется на :8080
```

В этом режиме секретные значения берутся из `secrets.properties`
(`spring.config.import=optional:secrets.properties`), а в Docker — из `.env`.
Два разных механизма для двух разных контуров; в репозиторий не попадает ни один из них.
