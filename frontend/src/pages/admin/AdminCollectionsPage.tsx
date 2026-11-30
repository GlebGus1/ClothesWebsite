import {useCallback, useEffect, useRef, useState} from 'react';
import {
  adminCollections,
  collectionProductOptions,
  createCollection,
  deleteCollection,
  releaseCollection,
  updateCollection,
} from '../../api/collections';
import {toApiError, type ApiRequestError as ApiError} from '../../api/http';
import {Spinner} from '../../components/Spinner';
import {CollectionFormPanel} from './CollectionFormPanel';
import type {CollectionDto, CollectionForm, CollectionProductOption} from '../../types/api';
import {shortDate} from '../../utils/format';

/**
 * Коллекции (дропы) в админке.
 *
 * Что это вообще такое в базе: таблица `collections`, а у футболки появилась
 * необязательная связь `collection_id`. Необязательная — принципиально: подавляющее
 * большинство товаров существует «вне полок», и удаление коллекции не должно
 * удалять товары (на них уже ссылаются заказы). Поэтому удаление коллекции на бэкенде только
 * «отвязывает» товары (UPDATE tshirts SET collection_id = NULL).
 *
 * Быстрый переключатель «активна» сделан через обычный PUT формы: отдельного
 * эндпоинта для активности нет, и это правильно — форма одна, правила валидации
 * в одном месте (название обязательное, цвет — HEX).
 *
 * Два момента, за которыми раньше приходилось «бегать»:
 *  1) «редактировать» открывает форму НАД таблицей, и на длинном списке админ не
 *     видел, что форма уже открыта: панель уезжает в верх экрана сама, а строка
 *     подсвечивается, чтобы было видно, КАКУЮ полку вы правите;
 *  2) «выпустить весь дроп в продажу» — одна кнопка на строку: сервер одним запросом
 *     ставит всем товарам коллекции is_disabled = false и available = true
 *     (иначе выпуск партии = 200 кликов по «вернуть в продажу» в таблице товаров).
 */
export function AdminCollectionsPage() {
  const [collections, setCollections] = useState<CollectionDto[] | null>(null);
  const [error, setError] = useState<ApiError | null>(null);
  const [feedback, setFeedback] = useState<string | null>(null);
  const [editing, setEditing] = useState<CollectionDto | null>(null);
  const [formOpen, setFormOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [busyId, setBusyId] = useState<number | null>(null);
  // список товаров для чекбоксов «что лежит в дропе»; null — ещё не приехал
  const [products, setProducts] = useState<CollectionProductOption[] | null>(null);
  const formRef = useRef<HTMLDivElement | null>(null);

  const load = useCallback(() => {
    return adminCollections()
      .then(setCollections)
      .catch((err) => setError(toApiError(err)));
  }, []);

  useEffect(() => {
    void load();
    // список товаров грузится параллельно и НЕ должен ронять страницу админа,
    // если не ответил: форма коллекции тогда просто скажет «загружаем список…»
    collectionProductOptions()
      .then(setProducts)
      .catch(() => setProducts([]));
  }, [load]);

  function toForm(collection: CollectionDto): CollectionForm {
    return {
      name: collection.name,
      description: collection.description ?? '',
      badgeColor: collection.badgeColor ?? '#b45309',
      active: collection.active,
    };
  }

  async function handleSubmit(form: CollectionForm) {
    setSaving(true);
    setError(null);
    try {
      const saved = editing
        ? await updateCollection(editing.id, form)
        : await createCollection(form);
      setFeedback(`Коллекция «${saved.name}» сохранена (товаров на полке: ${saved.productsCount})`);
      closeForm();
      await Promise.all([load(), reloadProducts()]);
    } catch (err) {
      setError(toApiError(err));
    } finally {
      setSaving(false);
    }
  }

  /**
   * Состав полки поменялся — список «в какой полке товар сейчас» нужно обновить,
   * иначе при следующем открытии формы чекбоксы возьмутся из устаревшего кэша.
   */
  function reloadProducts() {
    return collectionProductOptions()
      .then(setProducts)
      .catch(() => setProducts([]));
  }

  /** «Выпустить всю коллекцию в продажу» — один запрос на весь дроп. */
  async function handleRelease(collection: CollectionDto) {
    if (
      !window.confirm(
        `Выпустить коллекцию «${collection.name}» в продажу? Все её товары (${collection.productsCount}) ` +
          'станут видимыми в каталоге и «в наличии», включая ранее проданные и скрытые.',
      )
    ) {
      return;
    }
    setBusyId(collection.id);
    setError(null);
    try {
      const result = await releaseCollection(collection.id);
      setFeedback(
        `Коллекция «${result.name}» выпущена в продажу: позиций ${result.productsCount}, обновлено ${result.releasedCount}.`,
      );
      await Promise.all([load(), reloadProducts()]);
    } catch (err) {
      setError(toApiError(err));
    } finally {
      setBusyId(null);
    }
  }

  async function handleToggleActive(collection: CollectionDto) {
    setBusyId(collection.id);
    setError(null);
    try {
      await updateCollection(collection.id, {...toForm(collection), active: !collection.active});
      setFeedback(`Коллекция «${collection.name}» ${collection.active ? 'скрыта от покупателей' : 'снова видна в каталоге'}`);
      await load();
    } catch (err) {
      setError(toApiError(err));
    } finally {
      setBusyId(null);
    }
  }

  async function handleDelete(collection: CollectionDto) {
    if (
      !window.confirm(
        `Удалить коллекцию «${collection.name}»? Её товары (${collection.productsCount}) останутся в каталоге — ` +
          'просто перестанут относиться к дропу.',
      )
    ) {
      return;
    }
    setError(null);
    try {
      await deleteCollection(collection.id);
      setFeedback(`Коллекция «${collection.name}» удалена, товары остались`);
      if (editing?.id === collection.id) {
        closeForm();
      }
      await load();
    } catch (err) {
      setError(toApiError(err));
    }
  }

  function openCreate() {
    setEditing(null);
    setFormOpen(true);
    setFeedback(null);
  }

  function openEdit(collection: CollectionDto) {
    setEditing(collection);
    setFormOpen(true);
    setFeedback(null);
  }

  /**
   * После «редактировать» панель формы может оказаться выше таблицы (на длинном
   * списке — за пределами экрана), и админ думает, что кнопка не работает. Поэтому
   * при открытии панели скроллим к ней; row в таблице подсвечен как редактируемая.
   */
  useEffect(() => {
    if (formOpen && formRef.current) {
      formRef.current.scrollIntoView({behavior: 'smooth', block: 'start'});
    }
  }, [formOpen, editing]);

  function closeForm() {
    setEditing(null);
    setFormOpen(false);
  }

  if (error && !collections) {
    return <p className='alert alert--error'>{error.message}</p>;
  }
  if (!collections) {
    return <Spinner />;
  }

  return (
    <section className='page'>
      <h1 className='page__title'>Коллекции и дропы ({collections.length})</h1>

      {error && <p className='alert alert--error'>{error.message}</p>}
      {feedback && <p className='alert alert--success'>{feedback}</p>}

      <div className='page__actions'>
        <button type='button' className='btn btn--primary' onClick={openCreate} disabled={formOpen}>
          создать коллекцию
        </button>
      </div>

      {formOpen && (
        // key -> при переключении «новая -> правим #3» форма пересоздаётся и поля
        // берут значения нужной коллекции, а не остаются от прошлой записи
        <div ref={formRef}>
          <CollectionFormPanel
            key={editing ? `edit-${editing.id}` : 'create'}
            initial={editing}
            products={products}
            busy={saving}
            onSubmit={handleSubmit}
            onCancel={closeForm}
          />
        </div>
      )}

      {collections.length === 0 && <p className='empty'>Коллекций нет — создайте первую, и в каталоге появится баннер с дропами.</p>}

      {collections.length > 0 && (
        <div className='table-wrap'>
          <table className='table'>
            <thead>
              <tr>
                <th>Коллекция</th>
                <th>Описание</th>
                <th>Товаров</th>
                <th>Создана</th>
                <th>Витрина</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              {collections.map((collection) => (
                <tr key={collection.id} className={`${collection.active ? '' : 'is-muted'} ${editing?.id === collection.id ? 'is-editing' : ''}`}>
                  <td>
                    <span className='dot' style={{background: collection.badgeColor ?? 'var(--color-primary)'}} aria-hidden='true' />
                    <b>{collection.name}</b>
                    <div className='muted'>{collection.badgeColor ?? 'цвет по умолчанию'}</div>
                  </td>
                  <td>{collection.description || <span className='muted'>—</span>}</td>
                  <td>{collection.productsCount}</td>
                  <td>{shortDate(collection.createdAt)}</td>
                  <td>
                    {collection.active ? (
                      <span className='badge badge--delivered'>показывается</span>
                    ) : (
                      <span className='badge badge--muted'>скрыта</span>
                    )}
                  </td>
                  <td className='table__actions'>
                    <button type='button' className='btn btn--ghost btn--small' onClick={() => openEdit(collection)}>
                      {editing?.id === collection.id && formOpen ? 'редактируется…' : 'редактировать'}
                    </button>
                    <button
                      type='button'
                      className='btn btn--small'
                      onClick={() => handleRelease(collection)}
                      disabled={busyId === collection.id || collection.productsCount === 0}
                      title='Все товары коллекции станут видны в каталоге и снова в наличии — одним запросом'
                    >
                      {busyId === collection.id ? 'выпускаем…' : 'выпустить всю коллекцию в продажу'}
                    </button>
                    <button
                      type='button'
                      className='btn btn--small btn--primary'
                      onClick={() => handleToggleActive(collection)}
                      disabled={busyId === collection.id}
                      title={collection.active ? 'Скрыть полку от покупателей' : 'Показать полку в каталоге'}
                    >
                      {collection.active ? 'скрыть' : 'показать'}
                    </button>
                    <button type='button' className='btn btn--danger btn--small' onClick={() => handleDelete(collection)}>
                      удалить
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
