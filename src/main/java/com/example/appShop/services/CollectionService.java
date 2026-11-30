package com.example.appShop.services;

import com.example.appShop.dto.CollectionDto;
import com.example.appShop.dto.CollectionFormRequest;
import com.example.appShop.dto.CollectionProductOptionDto;
import com.example.appShop.dto.CollectionReleaseDto;
import com.example.appShop.entities.Collection;
import com.example.appShop.entities.TShirt;
import com.example.appShop.exceptions.ConflictException;
import com.example.appShop.exceptions.NotFoundException;
import com.example.appShop.repositories.CollectionRepository;
import com.example.appShop.repositories.TShirtRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Коллекции (дропы) футболок: «Летний дроп», «Anime», «Оверсайз».
 *
 * Считаем, что коллекция — это маркетинговая полка, а не сущность, от которой зависит
 * жизнь товара:
 *  - товар без коллекции жить обязан (collection = null);
 *  - при удалении коллекции мы ОТВЯЗЫВАЕМ товары (set null), а не удаляем их:
 *    на них уже есть заказы, и удалять позицию заказа из-за снятой полки — зло.
 *
 * Сколько товаров в коллекции, считаем одним запросом на весь список (group by),
 * а не «count на каждую коллекцию» (классическая N+1 ловушка).
 */
@Service
public class CollectionService {

    private static final Logger log = LoggerFactory.getLogger(CollectionService.class);

    private final CollectionRepository collectionRepository;
    private final TShirtRepository tShirtRepository;

    public CollectionService(CollectionRepository collectionRepository, TShirtRepository tShirtRepository) {
        this.collectionRepository = collectionRepository;
        this.tShirtRepository = tShirtRepository;
    }

    /** Витрина: только активные коллекции (баннер и чипсы на каталоге). */
    @Transactional(readOnly = true)
    public List<CollectionDto> findActive() {
        // Счётчик «для покупателя» считается по тем же правилам, что и фильтр каталога
        // (не скрыт + в наличии), чтобы цифра на чипсе совпадала со списком после клика.
        return toDtos(collectionRepository.findByActiveTrueOrderByIdDesc(), counts(true));
    }

    /** Админка: все коллекции, активные первыми, с счётчиком товаров (включая снятые с продажи). */
    @Transactional(readOnly = true)
    public List<CollectionDto> findAll() {
        return toDtos(collectionRepository.findAllByOrderByActiveDescIdDesc(), counts(false));
    }

    @Transactional
    public CollectionDto create(CollectionFormRequest form) {
        String name = form.name().trim();
        if (collectionRepository.existsByNameIgnoreCase(name)) {
            throw new ConflictException("Коллекция с таким названием уже есть: " + name);
        }
        Collection collection = new Collection();
        apply(collection, form, name);
        Collection saved = collectionRepository.save(collection);
        applyProducts(saved, form.productIds());
        return toDto(saved, countOf(saved.getId()));
    }

    @Transactional
    public CollectionDto update(long id, CollectionFormRequest form) {
        Collection collection = getOrThrow(id);
        String name = form.name().trim();
        boolean sameName = collection.getName().equalsIgnoreCase(name);
        if (!sameName && collectionRepository.existsByNameIgnoreCase(name)) {
            throw new ConflictException("Коллекция с таким названием уже есть: " + name);
        }
        apply(collection, form, name);
        Collection saved = collectionRepository.save(collection);
        // null в productIds = «состав полки не трогали»: иначе любая правка названия
        // чистила бы коллекцию, если клиент не передал список товаров.
        if (form.touchesProducts()) {
            applyProducts(saved, form.productIds());
        }
        return toDto(saved, countOf(saved.getId()));
    }

    /**
     * «Выпустить всю коллекцию в продажу» — один запрос на весь дроп:
     * у всех товаров коллекции is_disabled = false и available = true.
     *
     * Делаем именно bulk UPDATE (а не «прочитали N сущностей и сохранили»), потому что
     * дроп — это 20–200 позиций, и постраничное saveAll() дало бы столько же запросов
     * и «полураспавшийся» дроп, если второй запрос упадёт.
     */
    @Transactional
    public CollectionReleaseDto releaseAllToSale(long id) {
        Collection collection = getOrThrow(id);
        long products = tShirtRepository.countOfCollection(id);
        if (products == 0) {
            return new CollectionReleaseDto(id, collection.getName(), 0L, 0);
        }
        int released = tShirtRepository.releaseCollection(id);
        log.info("Коллекция id={} ({}) выпущена в продажу: позиций {}, обновлено {}", id, collection.getName(),
                products, released);
        return new CollectionReleaseDto(id, collection.getName(), products, released);
    }

    /**
     * Удаление коллекции. Товары остаются на месте — у них просто пропадает полка
     * (collection_id = null). Заказы при этом не страдают вовсе.
     */
    @Transactional
    public void delete(long id) {
        Collection collection = getOrThrow(id);
        int unlinked = tShirtRepository.clearCollection(id);
        collectionRepository.delete(collection);
        log.info("Удалена коллекция id={} ({} товаров отвязаны)", id, unlinked);
    }

    /**
     * Все товары для чекбокс-списка в форме коллекции. Сортировка «свежие сверху» —
     * в дроп чаще всего добавляют то, что загрузили вчера, а не позицию месячной давности.
     */
    @Transactional(readOnly = true)
    public List<CollectionProductOptionDto> productOptions() {
        return tShirtRepository.findAll(Sort.by(Sort.Direction.DESC, "id")).stream()
                .map(product -> new CollectionProductOptionDto(
                        product.getId(),
                        product.getName(),
                        product.getSize(),
                        product.getPrice(),
                        product.isAvailable(),
                        product.isDisabled(),
                        product.getCollection() == null ? null : product.getCollection().getId()))
                .toList();
    }

    /** id коллекции по названию (для импорта/отладки); без названия — 404. */
    @Transactional(readOnly = true)
    public Collection getOrThrow(long id) {
        return collectionRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Коллекция", id));
    }

    /**
     * Используется сервисом товаров: проверить, что админ прислал существующую коллекцию.
     * null возвращаем, когда клиент поля не трогал.
     */
    @Transactional(readOnly = true)
    public Collection resolveOrNull(Long collectionId) {
        if (collectionId == null) {
            return null;
        }
        return getOrThrow(collectionId);
    }

    private void apply(Collection collection, CollectionFormRequest form, String name) {
        collection.setName(name);
        collection.setDescription(form.description() == null ? null : form.description().trim());
        collection.setBadgeColor(form.normalizedBadgeColor());
        collection.setActive(form.isActiveOrDefault());
    }

    private long countOf(long collectionId) {
        return tShirtRepository.countOfCollection(collectionId);
    }

    /**
     * Массово приводим состав полки к отмеченному в форме списку товаров:
     *  - отмеченные — привязываем (одна операция на 5+ товаров, а не «открыть 5 карточек»);
     *  - те, что были в коллекции и остались неотмеченными — отвязываем (null);
     *  - id, которых нет в базе, игнорируем с записью в лог: мусорный параметр не должен
     *    ронять сохранение всей коллекции.
     */
    private void applyProducts(Collection collection, List<Long> requestedIds) {
        if (requestedIds == null) {
            return;
        }
        Set<Long> wanted = new LinkedHashSet<>(requestedIds.stream().filter(Objects::nonNull).toList());

        List<TShirt> candidates = wanted.isEmpty() ? List.of() : tShirtRepository.findAllById(wanted);
        if (candidates.size() < wanted.size()) {
            log.warn("Коллекция id={}: часть указанных товаров не найдена (запрошено {}, найдено {})",
                    collection.getId(), wanted.size(), candidates.size());
        }

        List<TShirt> changed = new ArrayList<>();
        for (TShirt product : tShirtRepository.findByCollectionId(collection.getId())) {
            if (!wanted.contains(product.getId())) {
                product.setCollection(null);
                changed.add(product);
            }
        }
        for (TShirt product : candidates) {
            Long currentId = product.getCollection() == null ? null : product.getCollection().getId();
            if (!Objects.equals(currentId, collection.getId())) {
                product.setCollection(collection);
                changed.add(product);
            }
        }
        if (!changed.isEmpty()) {
            tShirtRepository.saveAll(changed);
        }
    }

    /** id -> количество товаров. Один group by на весь список (ловушка N+1 закрыта). */
    private Map<Long, Long> counts(boolean storefrontOnly) {
        List<CollectionRepository.CollectionProductsRow> rows = storefrontOnly
                ? collectionRepository.countStorefrontProducts()
                : collectionRepository.countProducts();

        Map<Long, Long> counts = new HashMap<>();
        for (CollectionRepository.CollectionProductsRow row : rows) {
            counts.put(row.getCollectionId(), row.getProductsCount());
        }
        return counts;
    }

    private List<CollectionDto> toDtos(List<Collection> collections, Map<Long, Long> counts) {
        return collections.stream()
                .map(collection -> toDto(collection, counts.getOrDefault(collection.getId(), 0L)))
                .toList();
    }

    private CollectionDto toDto(Collection collection, long productsCount) {
        return new CollectionDto(
                collection.getId(),
                collection.getName(),
                collection.getDescription(),
                collection.getBadgeColor(),
                collection.isActive(),
                collection.getCreatedAt(),
                productsCount);
    }
}
