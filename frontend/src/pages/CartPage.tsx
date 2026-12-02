import {useEffect, useRef, useState} from 'react';
import {Link} from 'react-router-dom';
import {imageUrl} from '../api/http';
import {PromoCodeBox, PromoTotals} from '../components/PromoCodeBox';
import {useCart} from '../context/CartContext';
import {usePromo} from '../hooks/usePromo';
import {money} from '../utils/format';

/**
 * Корзина живёт в localStorage и отправляется на сервер списком id (tshirtIds).
 * Цены и названия здесь «для красоты»: итог к заказу сервер считает сам по ценам
 * из БД (OrderService), поэтому обмануть фронтенд изменённой ценой нельзя.
 *
 * Промокод можно ввести уже здесь — сумма и скидка приходят с сервера, а сам код
 * хранится в CartContext и переносится на страницу оформления.
 */
export function CartPage() {
  const {items, remove, total, count, unavailableIds, refreshAvailability} = useCart();
  const promo = usePromo(items.map((item) => item.id));
  const [checking, setChecking] = useState(false);
  // «корзина лежала открытой»: идём на сервер за актуальным статусом позиций один раз
  const checkedOnMount = useRef(false);

  useEffect(() => {
    if (checkedOnMount.current || count === 0) {
      return;
    }
    checkedOnMount.current = true;
    void refreshAvailability();
  }, [count, refreshAvailability]);

  async function recheck() {
    setChecking(true);
    try {
      await refreshAvailability();
    } finally {
      setChecking(false);
    }
  }

  if (count === 0) {
    return (
      <section className='page'>
        <h1 className='page__title'>Корзина</h1>
        <p className='empty'>
          Корзина пуста. <Link to='/catalog'>выбрать футболки</Link>
        </p>
      </section>
    );
  }

  return (
    <section className='page'>
      <h1 className='page__title'>Корзина ({count})</h1>

      {unavailableIds.length > 0 && (
        <div className='alert alert--warn' role='alert'>
          <p className='alert__title'>
            Товаров с этим id больше нет в продаже — их купили или сняли с продажи. Убери подсвеченные позиции, чтобы
            оформить заказ.
          </p>
        </div>
      )}

      <ul className='cart'>
        {items.map((item) => {
          const gone = unavailableIds.includes(item.id);
          return (
            <li key={item.id} className={`cart__item${gone ? ' is-unavailable' : ''}`}>
              <Link to={`/product/${item.id}`} className='cart__media'>
                {item.previewImageId ? (
                  <img src={imageUrl(item.previewImageId)} alt={item.name} loading='lazy' />
                ) : (
                  <span className='card__placeholder'>нет фото</span>
                )}
              </Link>
              <div className='cart__info'>
                <Link to={`/product/${item.id}`} className='cart__name'>
                  {item.name}
                </Link>
                <span className='cart__meta'>размер: {item.size ?? '—'}</span>
                {gone && <span className='cart__flag'>только что купили другой покупатель</span>}
              </div>
              <span className='cart__price'>{money(item.price)}</span>
              <button type='button' className='btn btn--ghost btn--small' onClick={() => remove(item.id)}>
                удалить
              </button>
            </li>
          );
        })}
      </ul>

      <PromoCodeBox
        savedCode={promo.savedCode}
        applied={promo.applied}
        error={promo.error}
        busy={promo.busy}
        disabled={count === 0}
        onApply={promo.applyCode}
        onClear={promo.clearCode}
      />

      <PromoTotals subtotal={total} promo={promo.applied} />

      <div className='cart__total'>
        <span>Итого</span>
        <b>{money(promo.applied?.totals.total ?? total)}</b>
      </div>

      <div className='page__actions'>
        <Link to='/checkout' className='btn btn--primary btn--large'>
          оформить заказ
        </Link>
        <Link to='/catalog' className='btn btn--ghost'>
          продолжить покупки
        </Link>
        <button type='button' className='btn btn--ghost btn--small' onClick={recheck} disabled={checking}>
          {checking ? 'проверяем наличие…' : 'проверить наличие'}
        </button>
      </div>
    </section>
  );
}
