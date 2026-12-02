import {Link, useLocation} from 'react-router-dom';
import {useCart} from '../context/CartContext';

/**
 * Нижняя навигация для телефонов (показывается CSS-ом только до 768px).
 *
 * Ровно четыре пункта — как в обычных маркетплейсах: больше пальцем не поместить.
 *   «Главная»   → /catalog            (витрина; гость попадает именно туда)
 *   «Заказы»    → /orders             (ProtectedRoute: гостя уведёт на /login)
 *   «Избранное» → /profile?tab=favorites
 *   «Профиль»   → /profile
 *
 * Корзина сознательно НЕ пятый пункт: она остаётся компактным «плавающим»
 * входом над панелью (см. .mobile-cart), чтобы панель не расползалась.
 *
 * Компонент живёт в <Layout>, а не в каждой странице: панель одна на всё
 * приложение, и состояние «активный пункт» считается по адресу, а не по клику.
 */

interface MobileTab {
  to: string;
  label: string;
  /** Чем именно подсветить пункт, когда адрес совпал (ссылки могут вести на один URL). */
  active: (pathname: string, search: string) => boolean;
  icon: JSX.Element;
}

const TABS: MobileTab[] = [
  {
    to: '/catalog',
    label: 'Главная',
    // карточка товара и корзина — часть «витрины»: подсвечиваем Главная, иначе
    // при открытии футболки панель вообще без активного пункта
    active: (path) => path === '/' || path.startsWith('/catalog') || path.startsWith('/product') || path.startsWith('/cart'),
    icon: (
      <svg viewBox='0 0 24 24' aria-hidden='true' focusable='false'>
        <path d='M3 10.5 12 4l9 6.5' />
        <path d='M5.5 9.5V20h13V9.5' />
      </svg>
    ),
  },
  {
    to: '/orders',
    label: 'Заказы',
    // /orders/123 (детали заказа) тоже считаем «Заказами»
    active: (path) => path.startsWith('/orders'),
    icon: (
      <svg viewBox='0 0 24 24' aria-hidden='true' focusable='false'>
        <path d='M4 7h16v13H4z' />
        <path d='M9 7V4.5h6V7' />
        <path d='M4 11.5h16' />
      </svg>
    ),
  },
  {
    to: '/profile?tab=favorites',
    label: 'Избранное',
    // «Профиль» и «Избранное» — один и тот же экран с разными вкладками (см. ProfilePage),
    // поэтому различаем их по query-параметру tab
    active: (path, search) => path.startsWith('/profile') && search.includes('tab=favorites'),
    icon: (
      <svg viewBox='0 0 24 24' aria-hidden='true' focusable='false'>
        <path d='M12 20s-7-4.4-7-9.3A3.7 3.7 0 0 1 12 8a3.7 3.7 0 0 1 7 2.7C19 15.6 12 20 12 20z' />
      </svg>
    ),
  },
  {
    to: '/profile',
    label: 'Профиль',
    active: (path, search) => path.startsWith('/profile') && !search.includes('tab=favorites'),
    icon: (
      <svg viewBox='0 0 24 24' aria-hidden='true' focusable='false'>
        <circle cx='12' cy='8' r='3.5' />
        <path d='M5 20c1.4-3.4 4-5 7-5s5.6 1.6 7 5' />
      </svg>
    ),
  },
];

export function MobileBottomNav() {
  const {pathname, search} = useLocation();
  const {count} = useCart();

  // админка — рабочий кабинет с таблицами и фильтрами, нижняя панель магазина там
  // только мешает (и уводит из разделов админки в витрину)
  if (pathname.startsWith('/admin')) {
    return null;
  }

  return (
    <>
      <Link to='/cart' className='mobile-cart' aria-label={`Корзина${count > 0 ? `, позиций: ${count}` : ', пустая'}`}>
        <svg viewBox='0 0 24 24' aria-hidden='true' focusable='false'>
          <path d='M4 6h2l1.6 9.5h10.4L20 6z' />
          <circle cx='9' cy='19.5' r='1.4' />
          <circle cx='17' cy='19.5' r='1.4' />
        </svg>
        {count > 0 && <span className='mobile-cart__badge'>{count}</span>}
      </Link>

      <nav className='mobile-nav' aria-label='Основная навигация магазина'>
        {TABS.map((tab) => (
          <Link
            key={tab.to}
            to={tab.to}
            className={`mobile-nav__item${tab.active(pathname, search) ? ' is-active' : ''}`}
            aria-current={tab.active(pathname, search) ? 'page' : undefined}
          >
            {tab.icon}
            <span>{tab.label}</span>
          </Link>
        ))}
      </nav>
    </>
  );
}
