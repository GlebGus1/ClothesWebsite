package com.example.appShop.repositories;

import com.example.appShop.entities.TShirt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Set;

@Repository
public interface TShirtRepository extends JpaRepository<TShirt, Long>, JpaSpecificationExecutor<TShirt> {

    /** Размеры для фильтра на фронтенде (чтобы не хардкодить весь диапазон размеров). */
    @Query("select distinct t.size from TShirt t where t.isDisabled = false and t.size is not null order by t.size")
    List<String> findDistinctSizes();

    /**
     * Топ самых просматриваемых товаров для дашборда. Скрытые (is_disabled=true)
     * не показываем: «мёртвый» товар в статистике только портит картину.
     */
    @Query("select t from TShirt t where t.isDisabled = false "
            + "order by coalesce(t.viewsCount, 0) desc, t.id desc")
    List<TShirt> findMostViewed(Pageable pageable);

    /**
     * Счётчик просмотров правим атомарным UPDATE, а не «прочитали сущность → +1 → save»:
     * два параллельных открытия карточки не потеряют второй просмотр, и нам не нужно
     * держать сущность в сессии ради одной цифры.
     */
    @Modifying
    @Query("update TShirt t set t.viewsCount = coalesce(t.viewsCount, 0) + 1 where t.id = :id")
    int increaseViewsCount(@Param("id") long id);

    /**
     * При удалении коллекции отвязываем товары (set null), а не удаляем их:
     * коллекция — маркетинговая полка, товар жить без полки обязан.
     */
    @Modifying
    @Query("update TShirt t set t.collection = null where t.collection.id = :collectionId")
    int clearCollection(@Param("collectionId") long collectionId);

    @Query("select count(t) from TShirt t where t.collection.id = :collectionId")
    long countOfCollection(@Param("collectionId") long collectionId);

    /** Товары конкретной коллекции (включая снятые с продажи) — для массового привязывания. */
    @Query("select t from TShirt t where t.collection.id = :collectionId")
    List<TShirt> findByCollectionId(@Param("collectionId") long collectionId);

    /**
     * «Выпустить всю коллекцию в продажу» одним запросом: и is_disabled, и available
     * правятся одним UPDATE, поэтому дроп нельзя «поймать» в момент, когда часть вещей
     * уже видна в каталоге, а часть ещё нет.
     */
    @Modifying
    @Query("update TShirt t set t.isDisabled = false, t.available = true where t.collection.id = :collectionId")
    int releaseCollection(@Param("collectionId") long collectionId);

    long countByIsDisabledFalse();

    /**
     * Какие из запрошенных id можно купить прямо сейчас (товар есть, не снят с продажи,
     * available=true). Возвращаем только id, а не сущности: проверке корзины не нужны
     * картинки и остальные поля, а их загрузка стоила бы лишних запросов к базе.
     */
    @Query("select t.id from TShirt t where t.id in :ids and t.isDisabled = false and t.available = true")
    Set<Long> findBuyableIds(@Param("ids") Collection<Long> ids);

    /**
     * Позиции заказа с блокировкой строк в базе (PESSIMISTIC_WRITE = «SELECT ... FOR UPDATE»
     * в MySQL). Зачем это нужно именно при оформлении заказа:
     *
     * Футболка в магазине существует в одном экземпляре. Без блокировки две параллельные
     * транзакции (две вкладки одного покупателя или два разных покупателя) успевают обе
     * прочитать строку с available=true, обе оформляют заказ — и одна и та же вещь уезжает
     * к двум людям.
     *
     * Как это работает простыми словами: первая транзакция блокирует прочитанные строки,
     * вторая обязана ДОЖДАТЬСЯ её завершения (commit/rollback), и только тогда читает
     * обновлённое значение available=false. Обмануть магазин «двойной покупкой» больше
     * нельзя — спор разрешает не Java, а сама база данных.
     *
     * Порядок «order by t.id» — не для красоты: транзакции блокируют строки в одном и том
     * же порядке, иначе два заказа с перекрывающимся набором позиций могли бы встать
     * в тупик (deadlock: первый ждёт вторую строку, вторая ждёт первую).
     *
     * ВАЖНО: вызывать строго внутри транзакции (@Transactional на OrderService.create),
     * иначе блокировка не имеет смысла — она живёт до конца транзакции.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from TShirt t where t.id in :ids order by t.id")
    List<TShirt> findAllByIdInForUpdate(@Param("ids") Collection<Long> ids);
}
