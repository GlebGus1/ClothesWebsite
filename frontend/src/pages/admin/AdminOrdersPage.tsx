import {useCallback, useEffect, useState} from 'react';
import {Link, useSearchParams} from 'react-router-dom';
import {adminOrders, changeOrderStatus, orderStatuses, removeOrderItem, restoreOrderItems} from '../../api/admin';
import {toApiError, type ApiRequestError} from '../../api/http';
import {OrderItemsList} from '../../components/OrderItemsList';
import {Pagination} from '../../components/Pagination';
import {Spinner} from '../../components/Spinner';
import type {OrderDto, OrderItemDto, OrderStatus, PageResponse} from '../../types/api';
import {dateTime, money, statusLabel} from '../../utils/format';

const FALLBACK_STATUSES = ['PROCESSING', 'IN_TRANSIT', 'DELIVERED', 'CANCELED'];

/**
 * Все заказы + смена статуса + возврат позиций отменённого заказа в продажу.
 *
 * Фильтр по статусу живёт в URL (?status=CANCELED) и выполняется базой: страница
 * всегда содержит ровно pageSize подходящих заказов. Если бы фильтр делался «в Java»
 * после выдачи страницы, админ видел бы то 3 заказа на странице, то 15 — и пагинация
 * стала бы неправдой.
 *
 * Возврат в продаж — отдельная кнопка, а НЕ автоматический эффект смены статуса:
 * отмена заказа не доказывает, что вещь физически вернулась на склад.
 *
 * Зато если ВСЕ позиции отменённого заказа уже снова «в наличии» (Field available =
 * true в OrderDto.Item), кнопка не нужна: она превращается в зелёную плашку
 * «Товары возвращены» — админ сразу видит, что делать ничего не осталось.
 *
 * Крестик у позиции убирает из заказа только ЭТУ позицию и пересчитывает сумму
 * (сервер считает сумму по оставшимся товарам, поэтому «подправить» её из браузера
 * нельзя). Сам товар остаётся и в каталоге, и в других заказах.
 */
export function AdminOrdersPage() {
  const [page, setPage] = useState<PageResponse<OrderDto> | null>(null);
  const [statuses, setStatuses] = useState<string[]>([]);
  const [pageNumber, setPageNumber] = useState(0);
  const [error, setError] = useState<ApiRequestError | null>(null);
  const [feedback, setFeedback] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<number | null>(null);

  const [searchParams, setSearchParams] = useSearchParams();
  const status = searchParams.get('status') ?? '';

  const load = useCallback(() => {
    setError(null);
    return adminOrders(pageNumber, 20, status || undefined)
      .then(setPage)
      .catch((err) => setError(toApiError(err)));
  }, [pageNumber, status]);

  useEffect(() => {
    orderStatuses()
      .then(setStatuses)
      .catch(() => setStatuses(FALLBACK_STATUSES));
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  function filterBy(next: string) {
    setPageNumber(0);
    setFeedback(null);
    const params = new URLSearchParams(searchParams);
    if (next === '') {
      params.delete('status');
    } else {
      params.set('status', next);
    }
    setSearchParams(params);
  }

  async function handleStatus(orderId: number, next: string) {
    setBusyId(orderId);
    setError(null);
    try {
      const updated = await changeOrderStatus(orderId, next as OrderStatus);
      setPage((current) =>
        current
          ? {...current, content: current.content.map((item) => (item.id === orderId ? updated : item))}
          : current,
      );
      setFeedback(
        next === 'CANCELED'
          ? `Заказ #${orderId} отменён. Товары сами в продажу НЕ вернулись — для этого есть кнопка «вернуть товары в продажу».`
          : `Заказ #${orderId}: статус «${statusLabel(next)}»`,
      );
    } catch (err) {
      setError(toApiError(err));
    } finally {
      setBusyId(null);
    }
  }

  async function handleRestoreItems(orderId: number) {
    if (
      !window.confirm(
        `Вернуть позиции заказа #${orderId} в продажу? Товары снова появятся в каталоге, ` +
          'но те, что уже ушли в других заказах, возвращены не будут.',
      )
    ) {
      return;
    }
    setBusyId(orderId);
    setError(null);
    try {
      const result = await restoreOrderItems(orderId);
      setPage((current) =>
        current
          ? {...current, content: current.content.map((item) => (item.id === orderId ? result.order : item))}
          : current,
      );
      const skipped = result.skippedNames.length
        ? ` Пропущено: ${result.skippedNames.join('; ')}.`
        : '';
      setFeedback(`Заказ #${orderId}: возвращено в продажу позиций — ${result.restoredCount}.${skipped}`);
    } catch (err) {
      setError(toApiError(err));
    } finally {
      setBusyId(null);
    }
  }

  /**
   * Убрать позицию из заказа. Сумма пересчитывается на сервере и приходит в ответе,
   * поэтому строку таблицы просто заменяем обновлённым заказом.
   */
  async function handleRemoveItem(orderId: number, item: OrderItemDto) {
    if (
      !window.confirm(
        `Убрать «${item.name}» из заказа #${orderId}? Сумма заказа уменьшится на ${money(item.price)}. ` +
          'Сам товар останется в каталоге и в других заказах — исчезнет только строка из этого заказа.',
      )
    ) {
      return;
    }
    setBusyId(orderId);
    setError(null);
    try {
      const updated = await removeOrderItem(orderId, item.id);
      setPage((current) =>
        current
          ? {...current, content: current.content.map((row) => (row.id === orderId ? updated : row))}
          : current,
      );
      setFeedback(`Заказ #${orderId}: позиция «${item.name}» убрана, сумма — ${money(updated.total)}`);
    } catch (err) {
      setError(toApiError(err));
    } finally {
      setBusyId(null);
    }
  }

  /**
   * Все ли позиции заказа уже снова в продаже. Только для отменённых заказов:
   * именно там админ жмёт «вернуть товары в продажу», и повторять операцию бессмысленно.
   */
  function itemsAlreadyReturned(order: OrderDto): boolean {
    return order.status === 'CANCELED' && order.items.length > 0 && order.items.every((item) => item.available);
  }

  const allStatuses = statuses.length ? statuses : FALLBACK_STATUSES;

  return (
    <section className='page'>
      <h1 className='page__title'>Все заказы (админ)</h1>

      <div className='chips' role='group' aria-label='Фильтр заказов по статусу'>
        <button type='button' className={`chip ${status === '' ? 'is-active' : ''}`} onClick={() => filterBy('')}>
          все
        </button>
        {allStatuses.map((value) => (
          <button
            key={value}
            type='button'
            className={`chip ${status === value ? 'is-active' : ''}`}
            onClick={() => filterBy(value)}
          >
            {statusLabel(value)}
          </button>
        ))}
      </div>

      {error && <p className='alert alert--error'>{error.message}</p>}
      {feedback && <p className='alert alert--success'>{feedback}</p>}
      {!page && <Spinner />}

      {page && (
        <div className='table-wrap'>
          <table className='table'>
            <thead>
              <tr>
                <th>№</th>
                <th>Покупатель</th>
                <th>Доставка</th>
                <th>Товары</th>
                <th>Сумма</th>
                <th>Создан</th>
                <th>Статус</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              {page.content.map((order) => (
                <tr key={order.id}>
                  <td>
                    <Link to={`/orders/${order.id}`}>#{order.id}</Link>
                  </td>
                  <td>
                    {order.customerEmail ?? '—'}
                    <div className='muted'>{order.nameOfUser}</div>
                  </td>
                  <td>
                    {order.postOffice}
                    <div className='muted'>
                      индекс {order.postalCode} · {order.phoneNumber}
                    </div>
                  </td>
                  <td>
                    <OrderItemsList
                      items={order.items}
                      variant='admin'
                      // на время запроса крестики скрываем: двойной клик по одной позиции
                      // отправил бы два DELETE, а второй уже вернул бы ошибку
                      onRemoveItem={busyId === order.id ? undefined : (item) => handleRemoveItem(order.id, item)}
                    />
                  </td>
                  <td>
                    {/* сумму берём из ответа сервера: в ней уже учтена скидка промокода */}
                    {money(order.total)}
                    {order.promoCode && (
                      <div className='muted'>
                        промокод {order.promoCode} −{order.discountPercent}% (скидка {money(order.discountAmount)})
                      </div>
                    )}
                  </td>
                  <td>{dateTime(order.createdAt)}</td>
                  <td>
                    <select
                      value={order.status}
                      disabled={busyId === order.id}
                      onChange={(event) => handleStatus(order.id, event.target.value)}
                      aria-label={`Статус заказа ${order.id}`}
                    >
                      {allStatuses.map((value) => (
                        <option key={value} value={value}>
                          {statusLabel(value)}
                        </option>
                      ))}
                    </select>
                  </td>
                  <td className='table__actions'>
                    {order.status === 'CANCELED' ? (
                      itemsAlreadyReturned(order) ? (
                        // позиция «возвращена» — это уже совершённый факт, кнопить повторно нечего
                        <span className='badge badge--delivered' title='Все позиции заказа снова в продаже'>
                          Товары возвращены
                        </span>
                      ) : (
                        <button
                          type='button'
                          className='btn btn--primary btn--small'
                          onClick={() => handleRestoreItems(order.id)}
                          disabled={busyId === order.id}
                          title='Позиции вернутся в каталог, кроме уже проданных в других заказах'
                        >
                          {busyId === order.id ? 'Возвращаем…' : 'вернуть товары в продажу'}
                        </button>
                      )
                    ) : (
                      <span className='muted'>—</span>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {page && page.content.length === 0 && <p className='empty'>Заказов с таким статусом нет.</p>}
      {page && <Pagination page={page} onChange={setPageNumber} />}
    </section>
  );
}
