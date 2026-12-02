import {useEffect, useRef, useState, type FormEvent} from 'react';
import {Link, useNavigate} from 'react-router-dom';
import {createOrder} from '../api/orders';
import {ApiRequestError, toApiError, type ApiRequestError as ApiError} from '../api/http';
import {ApiErrorBox} from '../components/ApiErrorBox';
import {PromoCodeBox, PromoTotals} from '../components/PromoCodeBox';
import {useAuth} from '../context/AuthContext';
import {useCart} from '../context/CartContext';
import {usePromo} from '../hooks/usePromo';
import {money} from '../utils/format';

const FIELD_NAMES: Record<string, string> = {
  nameOfUser: 'Имя получателя',
  postOffice: 'Отделение',
  postalCode: 'Индекс',
  phoneNumber: 'Телефон',
  tshirtIds: 'Корзина',
};

/**
 * Оформление заказа. Пользователь берётся из токена (в запросе его e-mail не передаём),
 * поэтому подделать «заказ на чужого пользователя» со фронтенда невозможно.
 * Ошибки валидации (индекс, телефон) приходят с бэкенда в ApiError.fields.
 */
export function CheckoutPage() {
  const {user} = useAuth();
  const {items, total, clear, count, remove, unavailableIds, markUnavailable, refreshAvailability} = useCart();
  const navigate = useNavigate();
  const [error, setError] = useState<ApiError | null>(null);
  const [busy, setBusy] = useState(false);
  const tshirtIds = items.map((item) => item.id);
  // применённый промокод и ПЕРЕСЧИТАННЫЕ сервером суммы (см. хук usePromo)
  const promo = usePromo(tshirtIds);

  // При входе в оформление один раз сверяем корзину с базой: пока покупатель
  // заполнял форму, часть позиций могла перестать быть доступной (её купили или
  // сняли с продажи). Предупредить дешевле, чем гонять POST /api/orders вслепую.
  const checkedOnMount = useRef(false);
  useEffect(() => {
    if (checkedOnMount.current) {
      return;
    }
    checkedOnMount.current = true;
    void refreshAvailability();
  }, [refreshAvailability]);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (count === 0) {
      setError(new ApiRequestError(undefined, 0, 'Корзина пуста', {tshirtIds: 'добавьте хотя бы один товар'}));
      return;
    }
    if (unavailableIds.length > 0) {
      setError(
        new ApiRequestError(undefined, 0, 'В корзине есть позиции, которые больше нельзя купить — убери их и повтори заказ.'),
      );
      return;
    }

    const data = new FormData(event.currentTarget);
    setBusy(true);
    try {
      const order = await createOrder({
        nameOfUser: String(data.get('nameOfUser')),
        postOffice: String(data.get('postOffice')),
        postalCode: String(data.get('postalCode')),
        phoneNumber: String(data.get('phoneNumber')),
        tshirtIds,
        // сервер сам найдёт код в БД и применит скидку; null = без кода
        promoCode: promo.applied?.code ?? null,
      });
      clear();
      navigate(`/orders/${order.id}`, {state: {created: true}});
    } catch (err) {
      const apiError = toApiError(err);
      setError(apiError);
      // Гонка двух покупателей: бэкенд заблокировал строку товара и вернул 400
      // со списком id. Подсвечиваем их и заодно перечитываем состояние ВСЕЙ
      // корзины — сервер знает актуальнее, чем наш localStorage.
      if (apiError.unavailableProductIds.length > 0) {
        markUnavailable(apiError.unavailableProductIds);
        await refreshAvailability();
      }
    } finally {
      setBusy(false);
    }
  }

  function dropUnavailable() {
    unavailableIds.forEach((id) => remove(id));
    setError(null);
  }

  if (count === 0) {
    return (
      <section className='page'>
        <h1 className='page__title'>Оформление заказа</h1>
        <p className='empty'>
          Сначала добавь товары. <Link to='/catalog'>в каталог</Link>
        </p>
      </section>
    );
  }

  return (
    <section className='page'>
      <h1 className='page__title'>Оформление заказа</h1>

      <div className='checkout'>
        <form className='form' onSubmit={handleSubmit}>
          <ApiErrorBox error={error} fieldNames={FIELD_NAMES} />

          {unavailableIds.length > 0 && (
            <div className='alert alert--warn' role='status'>
              <p className='alert__title'>
                К сожалению, один из выбранных товаров только что купил другой покупатель. Позиции, которые больше
                нельзя заказать, подсвечены — убери их из корзины и повтори заказ.
              </p>
              <div className='page__actions'>
                <button type='button' className='btn btn--ghost btn--small' onClick={dropUnavailable}>
                  убрать недоступные ({unavailableIds.length})
                </button>
              </div>
            </div>
          )}

          <label className='field'>
            <span>Имя получателя</span>
            <input name='nameOfUser' required defaultValue={user ? `${user.firstName} ${user.lastName}`.trim() : ''} />
          </label>

          <label className='field'>
            <span>Отделение получения</span>
            <input name='postOffice' required placeholder='Отделение 12, г. Киев' />
          </label>

          <div className='form__row'>
            <label className='field'>
              <span>Почтовый индекс (4–10 цифр)</span>
              <input name='postalCode' required pattern='\d{4,10}' inputMode='numeric' placeholder='70100' />
            </label>
            <label className='field'>
              <span>Телефон (7–15 цифр, можно с +)</span>
              <input name='phoneNumber' required pattern='\+?\d{7,15}' inputMode='tel' placeholder='+380631234567' />
            </label>
          </div>

          <button type='submit' className='btn btn--primary btn--large' disabled={busy}>
            {busy ? 'Отправляем…' : `заказ на ${money(promo.applied?.totals.total ?? total)}`}
          </button>
        </form>

        <aside className='checkout__summary'>
          <h2>Товары</h2>
          <ul>
            {items.map((item) => (
              <li key={item.id} className={unavailableIds.includes(item.id) ? 'is-unavailable' : undefined}>
                {item.name} <span>({item.size ?? '—'})</span> — {money(item.price)}
                {unavailableIds.includes(item.id) && <em> — нет в наличии</em>}
              </li>
            ))}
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

          <p className='checkout__total'>
            Итого: <b>{money(promo.applied?.totals.total ?? total)}</b>
          </p>
          <p className='form__hint'>Итог пересчитывается на сервере по ценам из базы данных.</p>
        </aside>
      </div>
    </section>
  );
}
