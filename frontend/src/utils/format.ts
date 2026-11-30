import type {OrderStatus} from '../types/api';

/**
 * Единый формат денег для всего интерфейса: «22,00 BYN» (белорусский рубль,
 * запятая как десятичный разделитель — так привычнее покупателю из РБ).
 *
 * Меняется ТОЛЬКО здесь: каталог, карточка, корзина, заказы, профиль, админка
 * и статистика берут цену из этой функции, поэтому смена валюты не оставляет
 * старых значков в половине страниц. Числа в базе остаются «голыми» — валютой
 * их делает только отображение (цена в БД к валюте не привязана).
 */
export const CURRENCY = 'BYN';

export const money = (value: number | null | undefined): string =>
  new Intl.NumberFormat('ru-RU', {minimumFractionDigits: 2, maximumFractionDigits: 2}).format(value ?? 0) +
  ` ${CURRENCY}`;

export const dateTime = (value: string | null | undefined): string =>
  value ? new Date(value).toLocaleString('ru-RU', {dateStyle: 'short', timeStyle: 'short'}) : '—';

/** Только дата (без времени) — например, срок действия промокода. */
export const shortDate = (value: string | null | undefined): string =>
  value ? new Date(value).toLocaleDateString('ru-RU') : '—';

/** Человекочитаемые статусы заказа (значения перечисления Order.OrderStatus). */
export const STATUS_LABELS: Record<OrderStatus, string> = {
  PROCESSING: 'Принимается',
  IN_TRANSIT: 'В пути',
  DELIVERED: 'Доставлен',
  CANCELED: 'Отменён',
};

export const statusLabel = (status: string): string =>
  STATUS_LABELS[status as OrderStatus] ?? status;

export const fileSize = (bytes: number): string => `${(bytes / 1024).toFixed(0)} КБ`;

/** Проценты для аналитики: один способ форматирования на все конверсии воронки. */
export const percent = (value: number | null | undefined): string => `${(value ?? 0).toFixed(1)}%`;
