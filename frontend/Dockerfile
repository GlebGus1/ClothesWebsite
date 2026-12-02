# syntax=docker/dockerfile:1
# ─────────────────────────────────────────────────────────────────────────────
# Фронтенд магазина: React + Vite (TypeScript).
#
# Идея: node_modules и Node.js нужны только чтобы СОБРАТЬ статику. Отдаёт её
# Nginx — лёгкий, быстрый, с готовыми gzip/кэшем и проксируем /api на бэкенд.
# В итоговом образе Node.js нет вообще.
# ─────────────────────────────────────────────────────────────────────────────

# ─── этап 1: сборка ──────────────────────────────────────────────────────────
FROM node:20-alpine AS build

WORKDIR /app

# Сначала зависимости, потом код: слой с node_modules переиспользуется, пока
# не менялся package-lock.json
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund

# Адрес API. В бою фронтенд и API для браузера — один источник (nginx проксирует
# /api), поэтому относительный /api правильный вариант: не нужен ни CORS, ни
# пересборка при смене домена. Менять не нужно, если вы не выносите API на другой адрес.
ARG VITE_API_URL=/api
ENV VITE_API_URL=$VITE_API_URL

COPY index.html tsconfig.json vite.config.ts ./
COPY src ./src
# tsc --noEmit внутри npm run build — сборка упадёт на ошибке типов, а не
# «тихо» соберёт битый фронтенд
RUN npm run build

# ─── этап 2: раздача статики + прокси к API ──────────────────────────────────
FROM nginx:1.27-alpine AS runtime

# Типовой конфиг nginx (с тестовой страницей) убираем, кладём свой
RUN rm -f /etc/nginx/conf.d/default.conf
COPY nginx.conf /etc/nginx/conf.d/app.conf

COPY --from=build /app/dist /usr/share/nginx/html

EXPOSE 80

# busybox-wget есть в alpine — им и проверяем, что nginx отвечает
HEALTHCHECK --interval=30s --timeout=3s --start-period=10s --retries=3 \
    CMD wget -qO- http://localhost/nginx-health > /dev/null || exit 1

CMD ["nginx", "-g", "daemon off;"]
