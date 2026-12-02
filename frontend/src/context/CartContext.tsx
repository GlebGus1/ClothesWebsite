import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {checkAvailability} from '../api/catalog';
import {trackCartAdd} from '../api/tracking';

/**
 * Корзина. Важно: позиция заказа = товар (размер у товара один). Бэкенд в
 * OrderService схлопывает tshirtIds в LinkedHashSet, поэтому количество здесь не нужно —
 * дубликаты отсекаются и во фронтенде, и на сервере (проверяется на сервере!).
 *
 * В корзине лежат только id/название/размер/цена/обложка — их достаточно для
 * отображения. Подойдёт как TShirtDto из каталога, так и TShirtDetailsDto со
 * страницы товара: лишние поля структурно не мешают, а цены «из воздуха» тут
 * нет — итог к заказу сервер считает сам по базе.
 */
export interface CartItem {
  id: number;
  name: string;
  size: string | null;
  price: number | null;
  previewImageId: number | null;
}

const STORAGE_KEY = 'clothes.cart';
/** Промокод храним отдельным ключом: применённый код должен пережить переход
 * «корзина -> оформление», но это ВСЕГО ЛИШЬ строка — скидку считает сервер. */
const PROMO_KEY = 'clothes.promo';
/** id позиций, которые бэкенд уже не пустит в заказ. Отдельный ключ — чтобы
 * подсветка пережила перезагрузку страницы, но сама корзина осталась чистой. */
const UNAVAILABLE_KEY = 'clothes.cart.unavailable';

interface CartContextValue {
  items: CartItem[];
  add: (product: CartItem) => void;
  remove: (id: number) => void;
  clear: () => void;
  has: (id: number) => boolean;
  count: number;
  total: number;
  /** Применённый промокод (null — без скидки). */
  promoCode: string | null;
  setPromoCode: (code: string | null) => void;
  /** id ушедших позиций: их купили, сняли с продажи или удалили из каталога. */
  unavailableIds: number[];
  isUnavailable: (id: number) => boolean;
  /** Подсветить ушедшие позиции (список id приходит в ответе 400 на POST /api/orders). */
  markUnavailable: (ids: number[]) => void;
  clearUnavailable: () => void;
  /**
   * Перепроверить корзину на сервере. Возвращает id, которых уже нельзя купить.
   * Ошибку не выбрасывает: корзина живёт в localStorage, и недоступный API
   * не должен превращать её в пустую или в красный экран.
   */
  refreshAvailability: () => Promise<number[]>;
}

const CartContext = createContext<CartContextValue | null>(null);

function readCart(): CartItem[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    const parsed = raw ? (JSON.parse(raw) as CartItem[]) : [];
    return Array.isArray(parsed) ? parsed.filter((item) => typeof item?.id === 'number') : [];
  } catch {
    return [];
  }
}

function readPromoCode(): string | null {
  try {
    const raw = localStorage.getItem(PROMO_KEY);
    return raw && raw.trim() ? raw.trim().toUpperCase() : null;
  } catch {
    return null;
  }
}

function readUnavailableIds(): number[] {
  try {
    const raw = localStorage.getItem(UNAVAILABLE_KEY);
    const parsed = raw ? (JSON.parse(raw) as number[]) : [];
    return Array.isArray(parsed) ? parsed.filter((id) => typeof id === 'number') : [];
  } catch {
    return [];
  }
}

export function CartProvider({children}: {children: ReactNode}) {
  const [items, setItems] = useState<CartItem[]>(readCart);
  const [promoCode, setPromoCodeState] = useState<string | null>(readPromoCode);
  const [unavailableIds, setUnavailableIds] = useState<number[]>(readUnavailableIds);
  // id в корзине держим отдельным «зеркалом»: функция add не должна читать items из
  // замыкания (иначе колбеса устаревала бы), а отправлять событие нужно ровно один раз
  const currentIds = useRef<Set<number>>(new Set(readCart().map((item) => item.id)));

  useEffect(() => {
    currentIds.current = new Set(items.map((item) => item.id));
  }, [items]);

  useEffect(() => {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(items));
  }, [items]);

  useEffect(() => {
    if (promoCode) {
      localStorage.setItem(PROMO_KEY, promoCode);
    } else {
      localStorage.removeItem(PROMO_KEY);
    }
  }, [promoCode]);

  useEffect(() => {
    if (unavailableIds.length > 0) {
      localStorage.setItem(UNAVAILABLE_KEY, JSON.stringify(unavailableIds));
    } else {
      localStorage.removeItem(UNAVAILABLE_KEY);
    }
  }, [unavailableIds]);

  const add = useCallback<CartContextValue['add']>((product) => {
    setItems((current) =>
      current.some((item) => item.id === product.id)
        ? current
        : [...current, {id: product.id, name: product.name, size: product.size ?? null, price: product.price ?? null, previewImageId: product.previewImageId ?? null}],
    );
    // Событие «добавили в корзину» — только для действительно новой позиции.
    // Отправка асинхронная и без ожидания: воронка не должна тормозить интерфейс,
    // а без согласия пользователя в cookie-баннере внутри trackCartAdd запроса нет.
    if (!currentIds.current.has(product.id)) {
      currentIds.current.add(product.id);
      void trackCartAdd(product.id);
    }
    // позицию добавили заново (например, после страницы товара) — старая отметка
    // «купили» больше не актуальна: актуальность перезапросит корзина/оформление
    setUnavailableIds((current) => (current.includes(product.id) ? current.filter((id) => id !== product.id) : current));
  }, []);

  const remove = useCallback((id: number) => setItems((current) => current.filter((item) => item.id !== id)), []);
  // вместе с заказом снимаем и промокод: код «одноразовый» для пользователя,
  // повторять его на следующий заказ — уже другой сценарий
  const clear = useCallback(() => {
    setItems([]);
    currentIds.current = new Set();
    setPromoCodeState(null);
    setUnavailableIds([]);
  }, []);
  const setPromoCode = useCallback((code: string | null) => {
    setPromoCodeState(code ? code.trim().toUpperCase() : null);
  }, []);
  const has = useCallback((id: number) => items.some((item) => item.id === id), [items]);

  const unavailableSet = useMemo(() => new Set(unavailableIds), [unavailableIds]);
  const isUnavailable = useCallback((id: number) => unavailableSet.has(id), [unavailableSet]);

  const markUnavailable = useCallback((ids: number[]) => {
    setUnavailableIds((current) => [...new Set([...current, ...ids])]);
  }, []);

  const clearUnavailable = useCallback(() => setUnavailableIds([]), []);

  const refreshAvailability = useCallback(async (): Promise<number[]> => {
    const ids = items.map((item) => item.id);
    if (ids.length === 0) {
      setUnavailableIds([]);
      return [];
    }
    try {
      const answer = await checkAvailability(ids);
      const gone = answer.unavailable ?? [];
      setUnavailableIds(gone);
      return gone;
    } catch {
      // Сервер не ответил — подсветку НЕ трогаем: лучше устаревшая подсказка,
      // чем исчезнувшая («товара нет» покупатель узнает только при заказе)
      return unavailableIds;
    }
  }, [items, unavailableIds]);

  // позицию убрали из корзины — «мёртвый» id подсвечивать незачем
  useEffect(() => {
    setUnavailableIds((current) => {
      const alive = current.filter((id) => items.some((item) => item.id === id));
      return alive.length === current.length ? current : alive;
    });
  }, [items]);

  const value = useMemo<CartContextValue>(
    () => ({
      items,
      add,
      remove,
      clear,
      has,
      count: items.length,
      total: items.reduce((sum, item) => sum + (item.price ?? 0), 0),
      promoCode,
      setPromoCode,
      unavailableIds,
      isUnavailable,
      markUnavailable,
      clearUnavailable,
      refreshAvailability,
    }),
    [items, add, remove, clear, has, promoCode, setPromoCode, unavailableIds, isUnavailable, markUnavailable, clearUnavailable, refreshAvailability],
  );

  return <CartContext.Provider value={value}>{children}</CartContext.Provider>;
}

export function useCart(): CartContextValue {
  const context = useContext(CartContext);
  if (!context) {
    throw new Error('useCart можно вызывать только внутри <CartProvider>');
  }
  return context;
}
