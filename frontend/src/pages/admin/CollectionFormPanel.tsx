import {useEffect, useMemo, useState, type FormEvent} from 'react';
import type {CollectionDto, CollectionForm, CollectionProductOption} from '../../types/api';
import {money} from '../../utils/format';

/**
 * Форма коллекции (дропа): название, описание, цвет бейджа, активность и
 * СОСТАВ ПОЛКИ — список всех товаров чекбоксами.
 *
 * Цвет — единственный «дизайнерский» параметр, который админ может задать сам,
 * и он же попадает в CSS карточек каталога. Поэтому на бэкенде поле проверено
 * регуляркой ^#?[0-9a-fA-F]{6}$: «название цвета» произвольным текстом быть не
 * может, а значит, его нельзя использовать как вектор для записи в style.
 *
 * Поле active важно для витрины: выключенная коллекция исчезает из чипсов и
 * баннера, но сами товары остаются на месте.
 *
 * Почему чекбоксы, а не «открыть 30 карточек товара»: дроп — это 20–200 позиций,
 * и раньше относить вещь к полке можно было только в форме товара (одна карточка —
 * одна позиция). Здесь админ отмечает галочками весь дроп целиком, а сервер одним
 * запросом привязывает отмеченное и ОТВЯЗЫВАЕТ то, что сняли с галочки
 * (см. CollectionService.applyProducts). Поэтому список товаров — это ИТОГОВЫЙ
 * состав полки, а не «что добавить».
 */
export function CollectionFormPanel({
  initial,
  products,
  busy,
  onSubmit,
  onCancel,
}: {
  initial: CollectionDto | null;
  /** Все товары каталога для чекбоксов; null — список ещё грузится. */
  products: CollectionProductOption[] | null;
  busy: boolean;
  onSubmit: (form: CollectionForm) => void;
  onCancel: () => void;
}) {
  // цвет по умолчанию = цвет бренда из дизайн-токенов, чтобы «новый дроп» не был
  // невидимым, пока админ не выбрал оттенок
  const [color, setColor] = useState(initial?.badgeColor ?? '#b45309');
  const [selected, setSelected] = useState<Set<number>>(() => idsOfCollection(initial, products));
  const [filter, setFilter] = useState('');

  // товары приезжают отдельным запросом: если к моменту открытия формы они ещё
  // не загрузились, отмечаем состав полки, как только список придёт
  useEffect(() => {
    if (products) {
      setSelected(idsOfCollection(initial, products));
    }
    // `initial` намеренно не в зависимостях: форма пересоздаётся по key={edit-<id>},
    // а лишний сброс стёр бы отметки, которые админ уже поменял
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [products]);

  const visible = useMemo(() => {
    const all = products ?? [];
    const needle = filter.trim().toLowerCase();
    if (!needle) {
      return all;
    }
    return all.filter(
      (product) => product.name.toLowerCase().includes(needle) || (product.size ?? '').toLowerCase().includes(needle),
    );
  }, [products, filter]);

  const selectedCount = selected.size;

  function toggle(id: number) {
    setSelected((current) => {
      const next = new Set(current);
      if (next.has(id)) {
        next.delete(id);
      } else {
        next.add(id);
      }
      return next;
    });
  }

  function markVisible(mark: boolean) {
    setSelected((current) => {
      const next = new Set(current);
      visible.forEach((product) => (mark ? next.add(product.id) : next.delete(product.id)));
      return next;
    });
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    onSubmit({
      name: String(data.get('name') ?? '').trim(),
      description: String(data.get('description') ?? '').trim(),
      badgeColor: color,
      active: data.get('active') === 'on',
      // массив всегда едет целиком: сервер приводит состав полки к нему
      productIds: [...selected],
    });
  }

  return (
    <form className='form panel' onSubmit={handleSubmit}>
      <h2 className='page__title page__title--small'>
        {initial ? `Коллекция #${initial.id} — ${initial.name}` : 'Новая коллекция'}
      </h2>

      <div className='form__row'>
        <label className='field'>
          <span>Название</span>
          <input name='name' required maxLength={80} defaultValue={initial?.name ?? ''} placeholder='Summer Drop' />
        </label>
        <label className='field field--narrow'>
          <span>Цвет бейджа</span>
          {/* input[type=color] всегда отдаёт #RRGGBB — ровно тот формат, который ждёт бэкенд */}
          <input type='color' value={color} onChange={(event) => setColor(event.target.value)} />
          <span className='muted'>{color}</span>
        </label>
      </div>

      <label className='field'>
        <span>Описание (показывается в баннере каталога)</span>
        <textarea name='description' rows={3} maxLength={1000} defaultValue={initial?.description ?? ''} />
      </label>

      <label className='checkbox'>
        <input type='checkbox' name='active' defaultChecked={initial?.active ?? true} />
        активна (покупатели видят эту полку в каталоге)
      </label>

      <div className='picker'>
        <div className='picker__head'>
          <b>Товары в дропе</b>
          <span className='muted'>
            {products === null ? 'загружаем список…' : `отмечено ${selectedCount} из ${products.length}`}
          </span>
        </div>

        <div className='picker__tools'>
          <input
            value={filter}
            onChange={(event) => setFilter(event.target.value)}
            placeholder='фильтр по названию или размеру'
            aria-label='Фильтр списка товаров'
          />
          <button type='button' className='btn btn--ghost btn--small' onClick={() => markVisible(true)} disabled={!products}>
            отметить видимые
          </button>
          <button type='button' className='btn btn--ghost btn--small' onClick={() => markVisible(false)} disabled={!products}>
            снять отметки
          </button>
        </div>

        {products !== null && products.length === 0 && (
          <p className='empty'>Товаров в каталоге нет — сначала добавьте позицию в разделе «Товары».</p>
        )}

        {visible.length > 0 && (
          <div className='picker__list'>
            {visible.map((product) => (
              <label className='picker__item' key={product.id}>
                <input type='checkbox' checked={selected.has(product.id)} onChange={() => toggle(product.id)} />
                <span className='picker__name'>
                  {product.name}
                  <span className='muted'>
                    {' '}
                    · #{product.id} · {product.size ?? '—'} · {money(product.price)}
                    {product.disabled ? ' · скрыт' : product.available ? '' : ' · продан'}
                    {foreignShelf(product, initial) && ` · был в полке #${product.collectionId}`}
                  </span>
                </span>
              </label>
            ))}
          </div>
        )}

        {products !== null && products.length > 0 && visible.length === 0 && (
          <p className='empty'>По фильтру «{filter}» ничего не найдено.</p>
        )}

        <p className='muted picker__note'>
          Сняли галочку с товара, который уже был в этом дропе, — он вернётся в обычный каталог (сам товар не удалится).
        </p>
      </div>

      <div className='page__actions'>
        <button type='submit' className='btn btn--primary' disabled={busy || products === null}>
          {busy ? 'Сохраняем…' : 'сохранить'}
        </button>
        <button type='button' className='btn btn--ghost' onClick={onCancel} disabled={busy}>
          отмена
        </button>
      </div>
    </form>
  );
}

/** Стартовый состав полки: товар относится к коллекции, если её id стоит на товаре. */
function idsOfCollection(initial: CollectionDto | null, products: CollectionProductOption[] | null): Set<number> {
  if (!initial || !products) {
    return new Set();
  }
  return new Set(products.filter((product) => product.collectionId === initial.id).map((product) => product.id));
}

/** Товар лежит на ДРУГОЙ полке — при привязке он уйдёт с прежней, и это надо видеть. */
function foreignShelf(product: CollectionProductOption, initial: CollectionDto | null): boolean {
  return product.collectionId !== null && product.collectionId !== initial?.id;
}
