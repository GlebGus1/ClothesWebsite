import {Link} from 'react-router-dom';
import {imageUrl} from '../api/http';
import type {OrderItemDto} from '../types/api';
import {money} from '../utils/format';

/**
 * Список позиций заказа мини-карточками: обложка, название, размер, цена.
 *
 * Раньше в таблице заказов админа позиции были одной строкой через запятую — по ней
 * невозможно понять, о какой именно вещи речь и где её править. Теперь у позиции есть
 * обложка (её принёс сервер в OrderDto.Item.previewImageId) и ссылка:
 *  - variant="admin"    → на форму товара (админу править),
 *  - variant="customer" → на карточку товара (покупателю смотреть).
 *
 * Фото и название ведут по одному адресу, но фото — отдельная ссылка: карточка
 * товара открывается и с картинки, как в каталоге. Размер превью фиксированный,
 * а object-fit: contain (см. styles/pages.css) — картинку НЕ режет: у нас фото
 * вертикальные, и «обрезка по центру» съедала воротник и принт.
 *
 * onRemoveItem передаёт только админка: крестик убирает ЭТУ позицию из заказа
 * (сервер пересчитывает сумму). Товар при этом не удаляется — удаляется строка заказа.
 *
 * Один компонент на два места намеренно: разница только в адресе ссылки и в кнопке
 * удаления, а вёрстка и формат цены должны быть одинаковыми, чтобы «одна и та же
 * позиция» в заказах покупателя и администратора выглядела идентично.
 */
export function OrderItemsList({
  items,
  variant = 'customer',
  onRemoveItem,
}: {
  items: OrderItemDto[];
  variant?: 'admin' | 'customer';
  onRemoveItem?: (item: OrderItemDto) => void;
}) {
  if (items.length === 0) {
    // заказ без позиций — легаси-строка из старой базы: не падаем, показываем текст
    return <span className='muted'>позиций нет</span>;
  }

  const productLink = (itemId: number) => (variant === 'admin' ? `/admin/products/edit/${itemId}` : `/product/${itemId}`);

  return (
    <ul className='order-items order-items--cards'>
      {items.map((item) => (
        <li className={`order-item ${onRemoveItem ? 'order-item--editable' : ''}`} key={`${item.id}-${item.name}`}>
          <Link className='order-item__thumb-link' to={productLink(item.id)} aria-label={`Открыть «${item.name}»`}>
            {item.previewImageId ? (
              <img className='order-item__thumb' src={imageUrl(item.previewImageId)} alt={item.name} loading='lazy' />
            ) : (
              <span className='order-item__thumb order-item__thumb--empty' aria-hidden='true' />
            )}
          </Link>

          <span className='order-item__text'>
            <Link to={productLink(item.id)}>{item.name}</Link>
            <span className='muted'>
              размер: {item.size ?? '—'} · {money(item.price)}
              {/* админу полезно видеть, числится ли вещь проданной: от этого зависит
                  смысл кнопки «вернуть товары в продажу» в строке заказа */}
              {variant === 'admin' && !item.available && ' · продана'}
            </span>
          </span>

          {onRemoveItem && (
            <button
              type='button'
              className='btn btn--icon'
              onClick={() => onRemoveItem(item)}
              title='Убрать эту позицию из заказа (сумма пересчитается)'
              aria-label={`Убрать «${item.name}» из заказа`}
            >
              <span aria-hidden='true'>✕</span>
            </button>
          )}
        </li>
      ))}
    </ul>
  );
}
