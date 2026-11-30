package com.example.appShop.repositories;

import com.example.appShop.entities.PromoCode;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Промокоды. Все методы — производные (derived) от имён: Hibernate сам строит
 * «upper(code) = upper(?)», поэтому поиск нечувствителен к регистру и одинаково
 * работает и в MySQL, и в H2 на тестах.
 */
@Repository
public interface PromoCodeRepository extends JpaRepository<PromoCode, Long> {

    Optional<PromoCode> findFirstByCodeIgnoreCase(String code);

    boolean existsByCodeIgnoreCase(String code);

    /** Порядок задаёт админка: свежие коды сверху. */
    List<PromoCode> findAllByOrderByIdDesc();

    /**
     * Атомарный «+1 к счётчику использований». Делаем UPDATE в базе, а не
     * «прочитали сущность → +1 → save»: два параллельных заказа с одним кодом
     * не потеряли бы один из них (классическая гонка read-modify-write).
     */
    @Modifying
    @Query("update PromoCode p set p.usedCount = coalesce(p.usedCount, 0) + 1 where p.id = :id")
    int increaseUsedCount(@Param("id") long id);
}
