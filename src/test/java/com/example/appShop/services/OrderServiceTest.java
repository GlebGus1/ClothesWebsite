package com.example.appShop.services;

import com.example.appShop.dto.CreateOrderRequest;
import com.example.appShop.dto.OrderDto;
import com.example.appShop.dto.RestoreItemsDto;
import com.example.appShop.entities.Order;
import com.example.appShop.entities.PromoCode;
import com.example.appShop.entities.TShirt;
import com.example.appShop.entities.User;
import com.example.appShop.events.NewOrderPlaced;
import com.example.appShop.exceptions.InvalidRequestException;
import com.example.appShop.exceptions.NotFoundException;
import com.example.appShop.exceptions.ProductUnavailableException;
import com.example.appShop.mapper.OrderMapper;
import com.example.appShop.repositories.OrderRepository;
import com.example.appShop.repositories.TShirtRepository;
import com.example.appShop.security.UserPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Заказы: проверяем безопасность (заказ всегда привязан к пользователю из токена)
 * и валидность корзины.
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private TShirtRepository tShirtRepository;
    @Mock
    private UserService userService;
    @Mock
    private PromoCodeService promoCodeService;
    /**
     * Публикатор событий нужен OrderService для уведомлений (Telegram о новом заказе).
     * Мокаем: в юнит-тесте нет ни транзакции, ни Telegram, но мы МОЖЕМ проверить,
     * что событие «заказ принят» опубликовано (и не опубликовано при ошибке).
     */
    @Mock
    private ApplicationEventPublisher events;

    @InjectMocks
    private OrderService orderService;

    @Spy
    private OrderMapper orderMapper = new OrderMapper();

    private static UserPrincipal buyer() {
        return new UserPrincipal(1L, "buyer@example.com", "hash", false);
    }

    private static User user() {
        User user = new User();
        user.setId(1L);
        user.setEmail("buyer@example.com");
        return user;
    }

    private static TShirt shirt(long id, boolean available, boolean disabled) {
        TShirt tShirt = new TShirt();
        tShirt.setId(id);
        tShirt.setName("Футболка " + id);
        tShirt.setSize("M");
        tShirt.setPrice(199.0);
        tShirt.setAvailable(available);
        tShirt.setDisabled(disabled);
        return tShirt;
    }

    private static CreateOrderRequest cart(List<Long> ids) {
        return new CreateOrderRequest(" Иван Петров ", " Отделение 12 ", " 01001 ", " +380631234567 ", ids, null);
    }

    private static CreateOrderRequest cart(List<Long> ids, String promoCode) {
        return new CreateOrderRequest("Иван Петров", "Отделение 12", "01001", "+380631234567", ids, promoCode);
    }

    private static PromoCode promo(String code, int percent) {
        PromoCode promoCode = new PromoCode();
        promoCode.setId(1L);
        promoCode.setCode(code);
        promoCode.setDiscountPercent(percent);
        promoCode.setActive(true);
        return promoCode;
    }

    @Test
    void orderIsBoundToUserFromToken() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> {
            Order order = inv.getArgument(0);
            order.setId(77L);
            return order;
        });

        OrderDto dto = orderService.create(cart(List.of(1L)), buyer());

        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        assertThat(saved.getValue().getUser().getEmail()).isEqualTo("buyer@example.com");
        assertThat(saved.getValue().getOrderStatus()).isEqualTo(Order.OrderStatus.PROCESSING);
        assertThat(dto.id()).isEqualTo(77L);
        assertThat(dto.items()).hasSize(1);
    }

    /**
     * Событие «заказ принят» — единственная точка, из которой растёт уведомление
     * администратору в Telegram. Проверяем, что оно публикуется ровно один раз
     * и содержит уже сохранённый заказ (с id), а при отказе — не публикуется вовсе.
     */
    @Test
    void acceptedOrderPublishesEventForNotifications() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 101L));

        orderService.create(cart(List.of(1L)), buyer());

        ArgumentCaptor<NewOrderPlaced> published = ArgumentCaptor.forClass(NewOrderPlaced.class);
        verify(events).publishEvent(published.capture());
        // в уведомлении должен быть реальный номер заказа, а не «заготовка без id»
        assertThat(published.getValue().order().id()).isEqualTo(101L);
        assertThat(published.getValue().order().items()).hasSize(1);
    }

    @Test
    void rejectedOrderPublishesNoNotification() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of());

        assertThatExceptionOfType(NotFoundException.class)
                .isThrownBy(() -> orderService.create(cart(List.of(999L)), buyer()));

        // заказа нет — админ не должен получить «новый заказ», которого не существует
        verify(events, never()).publishEvent(any(Object.class));
    }

    @Test
    void addressFieldsAreTrimmed() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 78L));

        orderService.create(cart(List.of(1L)), buyer());

        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        assertThat(saved.getValue().getNameOfUser()).isEqualTo("Иван Петров");
        assertThat(saved.getValue().getPostOffice()).isEqualTo("Отделение 12");
        assertThat(saved.getValue().getPhoneNumber()).isEqualTo("+380631234567");
    }

    @Test
    void duplicateItemsInCartAreMerged() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 78L));

        orderService.create(cart(List.of(1L, 1L, 1L)), buyer());

        // корзина — множество: один и тот же товар не превращается в три позиции
        verify(tShirtRepository).findAllByIdInForUpdate(new LinkedHashSet<>(List.of(1L)));
    }

    @Test
    void orderItemCarriesAvailabilityForAdminBadge() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 79L));

        OrderDto dto = orderService.create(cart(List.of(1L)), buyer());

        // свежий заказ: позиция уже снята с продажи, и OrderDto честно это показывает
        // (по этому флагу админка решает, нужна ли ещё кнопка «вернуть товары в продажу»)
        assertThat(dto.items()).singleElement().satisfies(item -> {
            assertThat(item.available()).isFalse();
            assertThat(item.name()).isEqualTo("Футболка 1");
        });
    }

    @Test
    void unknownProductStopsOrder() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of());

        assertThatExceptionOfType(NotFoundException.class)
                .isThrownBy(() -> orderService.create(cart(List.of(999L)), buyer()));
        verify(orderRepository, org.mockito.Mockito.never()).save(any());
    }

    @Test
    void purchasedProductsAreTakenOffSale() {
        TShirt first = shirt(1L, true, false);
        TShirt second = shirt(2L, true, false);
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(first, second));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 80L));

        orderService.create(cart(List.of(1L, 2L)), buyer());

        // вещи в единственном экземпляре: после заказа обе позиции больше не продаются
        assertThat(first.isAvailable()).isFalse();
        assertThat(second.isAvailable()).isFalse();
        verify(tShirtRepository).saveAll(List.of(first, second));
    }

    @Test
    void soldOutProductStopsOrderWithUserFriendlyMessage() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, false, false)));

        // «только что купил другой покупатель» — это не ошибка формы, а гонка за товар
        // в один экземпляр: отвечаем 400 и честно говорим, о какой позиции речь
        assertThatExceptionOfType(ProductUnavailableException.class)
                .isThrownBy(() -> orderService.create(cart(List.of(1L)), buyer()))
                .withMessage("К сожалению, один из выбранных товаров только что купил другой покупатель");

        // «нет в наличии» — заказ не создаём и списывать с продажи нечего
        verify(orderRepository, never()).save(any());
        verify(tShirtRepository, never()).saveAll(any());
    }

    @Test
    void unavailableProductsAreSentToFrontendAsIds() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any()))
                .thenReturn(List.of(shirt(1L, false, false), shirt(2L, true, false), shirt(3L, true, true)));

        ProductUnavailableException error = catchThrowableOfType(
                () -> orderService.create(cart(List.of(1L, 2L, 3L)), buyer()),
                ProductUnavailableException.class);

        // фронтенд подсвечивает в корзине конкретные позиции (1 — купили, 3 — сняли с продажи),
        // поэтому id уезжают вместе с текстом ошибки
        assertThat(error.getProductIds()).containsExactly(1L, 3L);
    }

    @Test
    void disabledProductStopsOrder() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, true)));

        assertThatExceptionOfType(ProductUnavailableException.class)
                .isThrownBy(() -> orderService.create(cart(List.of(1L)), buyer()));
    }

    @Test
    void orderKeepsPromoCodeSnapshotAndDiscount() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(promoCodeService.resolveOrNull("SALE10")).thenReturn(promo("SALE10", 10));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 90L));

        OrderDto dto = orderService.create(cart(List.of(1L), "SALE10"), buyer());

        ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
        verify(orderRepository).save(saved.capture());
        // в заказе — строка-«слепок»: даже если админ удалит промокод, скидка останется видна
        assertThat(saved.getValue().getPromoCode()).isEqualTo("SALE10");
        assertThat(saved.getValue().getDiscountPercent()).isEqualTo(10);

        // цену заказа (199.00) пересчитал сервер: скидка 10% = 19.90, к оплате 179.10
        assertThat(dto.discountAmount()).isEqualTo(19.90);
        assertThat(dto.total()).isEqualTo(179.10);
    }

    @Test
    void orderWithoutPromoCodeHasNoDiscount() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 91L));

        OrderDto dto = orderService.create(cart(List.of(1L)), buyer());

        verify(promoCodeService).resolveOrNull(null);
        assertThat(dto.promoCode()).isNull();
        assertThat(dto.discountPercent()).isZero();
        assertThat(dto.discountAmount()).isZero();
        assertThat(dto.total()).isEqualTo(199.00);
    }

    @Test
    void badPromoCodeStopsOrder() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(promoCodeService.resolveOrNull("EXPIRED")).thenThrow(new InvalidRequestException("Срок действия истёк"));

        assertThatExceptionOfType(InvalidRequestException.class)
                .isThrownBy(() -> orderService.create(cart(List.of(1L), "EXPIRED"), buyer()));
        verify(orderRepository, never()).save(any());
    }

    @Test
    void myOrdersFilterByEmailFromToken() {
        Order order = order(5L, user(), Order.OrderStatus.PROCESSING);
        when(orderRepository.findAllByUserEmailOrderByIdDesc(eq("buyer@example.com"), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(order)));

        Page<OrderDto> page = orderService.myOrders(buyer(), 0, 10);

        assertThat(page.getContent()).singleElement()
                .satisfies(dto -> assertThat(dto.id()).isEqualTo(5L));
    }

    @Test
    void pageSizeIsClampedToProtectDatabase() {
        when(orderRepository.findAllByUserEmailOrderByIdDesc(any(), any(Pageable.class)))
                .thenReturn(Page.empty());

        orderService.myOrders(buyer(), -5, 9999);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(orderRepository).findAllByUserEmailOrderByIdDesc(any(), pageable.capture());
        assertThat(pageable.getValue().getPageSize()).isEqualTo(50);
        assertThat(pageable.getValue().getPageNumber()).isZero();
    }

    @Test
    void adminChangesStatus() {
        Order order = order(9L, user(), Order.OrderStatus.PROCESSING);
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order));

        OrderDto dto = orderService.updateStatus(9L, Order.OrderStatus.IN_TRANSIT);

        assertThat(dto.status()).isEqualTo(Order.OrderStatus.IN_TRANSIT);
    }

    @Test
    void changingUnknownOrderGivesNotFound() {
        when(orderRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatExceptionOfType(NotFoundException.class)
                .isThrownBy(() -> orderService.updateStatus(404L, Order.OrderStatus.DELIVERED));
    }

    @Test
    void cancellingOrderDoesNotReturnProductsToSaleAutomatically() {
        TShirt item = shirt(1L, false, false); // после заказа она уже снята с продажи
        Order order = order(9L, user(), Order.OrderStatus.PROCESSING);
        order.setTshirts(List.of(item));
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order));

        OrderDto dto = orderService.updateStatus(9L, Order.OrderStatus.CANCELED);

        assertThat(dto.status()).isEqualTo(Order.OrderStatus.CANCELED);
        // ключевое правило магазина: отмена = только статус. Товар возвращается в продажу
        // вручную (кнопка + подтверждение), иначе одна и та же вещь может уехать дважды
        assertThat(item.isAvailable()).isFalse();
        verify(tShirtRepository, never()).saveAll(any());
    }

    @Test
    void restoreItemsReturnsToSaleOnlyHonestCandidates() {
        TShirt free = shirt(1L, false, false);              // вернём в продажу
        TShirt soldInAnotherOrder = shirt(2L, false, false); // уже уехал в другом заказе
        TShirt removedFromCatalog = shirt(3L, false, true);  // снят с продажи админом
        TShirt stillOnSale = shirt(4L, true, false);         // и так в продаже
        Order order = order(9L, user(), Order.OrderStatus.CANCELED);
        order.setTshirts(List.of(free, soldInAnotherOrder, removedFromCatalog, stillOnSale));
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order));
        when(orderRepository.findProductIdsSoldInOtherOrders(anyList(), eq(9L), eq(Order.OrderStatus.CANCELED)))
                .thenReturn(List.of(2L));

        RestoreItemsDto result = orderService.restoreItemsToSale(9L);

        assertThat(free.isAvailable()).isTrue();
        assertThat(soldInAnotherOrder.isAvailable()).isFalse();
        assertThat(removedFromCatalog.isAvailable()).isFalse();
        assertThat(stillOnSale.isAvailable()).isTrue();

        assertThat(result.restoredCount()).isEqualTo(1);
        verify(tShirtRepository).saveAll(List.of(free));
        // админ обязан видеть ПРИЧИНУ, почему позиция не вернулась
        assertThat(result.skippedNames()).containsExactly(
                "Футболка 2 (уже продан в другом заказе)",
                "Футболка 3 (товар снят с продажи)");
    }

    @Test
    void restoreItemsIsAllowedOnlyForCancelledOrders() {
        Order order = order(9L, user(), Order.OrderStatus.DELIVERED);
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order));

        assertThatExceptionOfType(InvalidRequestException.class)
                .isThrownBy(() -> orderService.restoreItemsToSale(9L))
                .withMessageContaining("DELIVERED");

        verify(tShirtRepository, never()).saveAll(any());
    }

    @Test
    void adminOrdersCanBeFilteredByStatusInDatabase() {
        when(orderRepository.findAllByOrderStatusOrderByIdDesc(eq(Order.OrderStatus.CANCELED), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(order(9L, user(), Order.OrderStatus.CANCELED))));

        Page<OrderDto> page = orderService.allOrders(0, 10, Order.OrderStatus.CANCELED);

        // фильтр делает база, а не «выборка всех заказов + фильтр в Java»
        verify(orderRepository, never()).findAllByOrderByIdDesc(any(Pageable.class));
        assertThat(page.getContent()).singleElement()
                .satisfies(dto -> assertThat(dto.status()).isEqualTo(Order.OrderStatus.CANCELED));
    }

    @Test
    void adminOrdersWithoutStatusFilterReturnEverything() {
        when(orderRepository.findAllByOrderByIdDesc(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(order(9L, user(), Order.OrderStatus.PROCESSING))));

        Page<OrderDto> page = orderService.allOrders(0, 10, null);

        verify(orderRepository).findAllByOrderByIdDesc(any(Pageable.class));
        verify(orderRepository, never()).findAllByOrderStatusOrderByIdDesc(any(), any(Pageable.class));
        assertThat(page.getContent()).hasSize(1);
    }

    @Test
    void userDoesNotSeeSomeoneElsesOrder() {
        User other = new User();
        other.setId(2L);
        other.setEmail("other@example.com");
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order(9L, other, Order.OrderStatus.PROCESSING)));

        // чужой заказ отдаём как 404, чтобы не подтверждать существование чужих заказов
        assertThatExceptionOfType(NotFoundException.class)
                .isThrownBy(() -> orderService.getForUser(9L, buyer()));
    }

    @Test
    void ownerSeesOwnOrder() {
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order(9L, user(), Order.OrderStatus.DELIVERED)));

        OrderDto dto = orderService.getForUser(9L, buyer());

        assertThat(dto.status()).isEqualTo(Order.OrderStatus.DELIVERED);
        assertThat(dto.customerEmail()).isEqualTo("buyer@example.com");
    }

    @Test
    void adminSeesAnyOrder() {
        User other = new User();
        other.setId(2L);
        other.setEmail("other@example.com");
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order(9L, other, Order.OrderStatus.PROCESSING)));

        UserPrincipal admin = new UserPrincipal(99L, "admin@example.com", "hash", true);

        orderService.getForUser(9L, admin);
        verify(orderRepository).findById(9L);
    }

    // ─── лимит промокода и удаление позиции из заказа ─────────────────────────

    @Test
    void orderCountsOnePromoCodeUse() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(promoCodeService.resolveOrNull("HUNDRED")).thenReturn(promo("HUNDRED", 10));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 95L));

        orderService.create(cart(List.of(1L), "HUNDRED"), buyer());

        // счётчик maxUses двигается ровно один раз за заказ и только в той же транзакции
        verify(promoCodeService).recordUsage(any(PromoCode.class));
    }

    @Test
    void orderWithoutPromoCodeDoesNotTouchUsageCounter() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of(shirt(1L, true, false)));
        when(orderRepository.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), 96L));

        orderService.create(cart(List.of(1L)), buyer());

        verify(promoCodeService, never()).recordUsage(any());
    }

    @Test
    void failedOrderDoesNotConsumePromoCodeQuota() {
        when(userService.getByEmailOrThrow("buyer@example.com")).thenReturn(user());
        // товара нет в базе → заказ не создаём, квоту промокода не тратим
        when(tShirtRepository.findAllByIdInForUpdate(any())).thenReturn(List.of());

        assertThatExceptionOfType(NotFoundException.class)
                .isThrownBy(() -> orderService.create(cart(List.of(1L), "HUNDRED"), buyer()));

        verify(promoCodeService, never()).recordUsage(any());
    }

    @Test
    void adminRemovesItemAndTotalIsRecalculated() {
        TShirt cheap = priced(1L, 100.0);
        TShirt expensive = priced(2L, 150.0);
        Order order = order(9L, user(), Order.OrderStatus.PROCESSING);
        order.setTshirts(new ArrayList<>(List.of(cheap, expensive)));
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        OrderDto dto = orderService.removeItem(9L, 2L);

        assertThat(dto.items()).extracting(OrderDto.Item::id).containsExactly(1L);
        // сумма заказа пересчитана по оставшейся позиции: было 250, стало 100
        assertThat(dto.total()).isEqualTo(100.0);
        assertThat(order.getTshirts()).hasSize(1);
        verify(tShirtRepository, never()).deleteById(anyLong());
        verify(tShirtRepository, never()).deleteAll();
    }

    @Test
    void removingForeignOrAlreadyRemovedItemGivesBadRequest() {
        Order order = order(9L, user(), Order.OrderStatus.PROCESSING);
        when(orderRepository.findById(9L)).thenReturn(Optional.of(order));

        assertThatExceptionOfType(InvalidRequestException.class)
                .isThrownBy(() -> orderService.removeItem(9L, 404L))
                .withMessageContaining("нет позиции");

        verify(orderRepository, never()).save(any());
    }

    private static TShirt priced(long id, double price) {
        TShirt tShirt = shirt(id, true, false);
        tShirt.setPrice(price);
        return tShirt;
    }

    private static Order withId(Order order, long id) {
        order.setId(id);
        return order;
    }

    private static Order order(long id, User user, Order.OrderStatus status) {
        Order order = new Order();
        order.setId(id);
        order.setUser(user);
        order.setOrderStatus(status);
        order.setNameOfUser("Иван Петров");
        order.setPostOffice("Отделение 12");
        order.setPostalCode("01001");
        order.setPhoneNumber("+380631234567");
        order.setTshirts(List.of(shirt(1L, true, false)));
        return order;
    }
}
