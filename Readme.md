# Система бронирования отелей

Микросервисный проект на Spring Boot: бронирование отелей с сагой между
`booking-service` и `hotels-service`, реестром сервисов Eureka, API Gateway,
JWT-аутентификацией, Swagger UI и H2 in-memory базой для демонстрации.

## Архитектура

| Компонент | Порт | Назначение |
|---|---|---|
| `eureka-server` | 8761 | Реестр сервисов и service discovery |
| `api-gateway` | 8080 | Маршрутизация через Eureka (`lb://`), блокировка internal-ручек |
| `booking-service` | 8081 | Пользователи, JWT, бронирования, сага, администрирование |
| `hotels-service` | 8082 | Отели, номера, рекомендации, временные блокировки слотов |

Взаимодействие:

```text
Client -> API Gateway -> booking-service
booking-service -> hotels-service: confirm-availability
booking-service -> hotels-service: release (компенсация при сбое)
```

Gateway не валидирует JWT: он только маршрутизирует запросы и проксирует
заголовок `Authorization`. Каждый сервис сам является OAuth2 Resource Server
и проверяет JWT у себя.

## Стек технологий

- Java 25
- Gradle 9.8.2
- Spring Boot 4.1.2
- Spring Cloud 2025.1.4
- Spring Cloud Gateway (WebFlux)
- Spring Cloud Eureka
- Spring Cloud OpenFeign
- Resilience4j CircuitBreaker
- Spring Security + OAuth2 Resource Server, JWT (HS256)
- Spring Data JPA
- H2 in-memory + Flyway
- Lombok, MapStruct
- OpenAPI Generator + springdoc-openapi / Swagger UI

## Запуск

Требования: JDK 25 и Gradle 9.8.2. Внешняя БД не нужна.

```bash
gradle -p eureka-server bootRun
gradle -p hotels-service bootRun   # 8082
gradle -p booking bootRun          # 8081
gradle -p api-gateway bootRun      # 8080
```

Если используется SDKMAN:

```bash
source ~/.sdkman/bin/sdkman-init.sh
```

Полезные адреса:

| Что | Адрес |
|---|---|
| Eureka UI | `http://localhost:8761` |
| Booking Swagger UI | `http://localhost:8081/swagger-ui.html` |
| Hotels Swagger UI | `http://localhost:8082/swagger-ui.html` |
| Booking H2 Console | `http://localhost:8081/h2-console` |
| Hotels H2 Console | `http://localhost:8082/h2-console` |

H2 Console: JDBC URL `jdbc:h2:mem:booking` или `jdbc:h2:mem:hotels`,
user `sa`, пароль пустой.

## Маршрутизация Gateway

| Внешний путь | Upstream | Фильтр |
|---|---|---|
| `/booking-service/**` | `lb://booking-service` | `StripPrefix=1` |
| `/hotels-service/**` | `lb://hotels-service` | `StripPrefix=1` |

Пример через Gateway:

```bash
curl -X POST http://localhost:8080/booking-service/auth \
  -H 'Content-Type: application/json' \
  -d '{"username":"user","password":"user"}'
```

Internal-ручки `confirm-availability` и `release` через Gateway недоступны:
фильтр возвращает `404`.

## Демо-данные

Данные создаются при старте сервисов, если включён сидинг
(`DEMO_SEED_ENABLED=true`, по умолчанию). H2 in-memory — данные сбрасываются
при перезапуске и создаются заново.

Пользователи `booking-service`:

| Логин | Пароль | Роль |
|---|---|---|
| `admin` | `admin` | ADMIN |
| `user` | `user` | USER |

Отели и номера `hotels-service`:

| Отель | Номера |
|---|---|
| Grand Hotel (id 1) | 101, 102, 103, 104 (`104` недоступен) |
| Seaside Resort (id 2) | 201, 202 |

Стартовые бронирования `booking-service`:

| ID | Владелец | roomId | Статус |
|---|---|---|---|
| 1 | `user` | 101 | CONFIRMED |
| 2 | `user` | 102 | PENDING |
| 3 | `user` | 103 | CANCELLED |
| 4 | `admin` | 201 | CONFIRMED |

`times_booked` у номеров: 101=3, 102=1, 103=7, 201=2, 202=0.

## API

### Booking API

| Метод | Путь | Доступ | Описание |
|---|---|---|---|
| `POST` | `/register` | public | Регистрация, возвращает JWT |
| `POST` | `/auth` | public | Аутентификация, возвращает JWT |
| `POST` | `/bookings` | USER/ADMIN | Создание брони, `autoSelect` или `roomId` |
| `GET` | `/bookings?page=0&size=20` | USER/ADMIN | История бронирований с пагинацией |
| `GET` | `/booking/{id}` | владелец/ADMIN | Получение брони |
| `DELETE` | `/booking/{id}` | владелец/ADMIN | Отмена, идемпотентна |
| `POST` | `/admin/bookings` | ADMIN | Создание брони для пользователя |
| `DELETE` | `/admin/bookings/{id}` | ADMIN | Отмена любой брони |

Для `POST /bookings`, `POST /admin/bookings` и `DELETE`-запросов обязателен
заголовок `X-Request-Id` (идемпотентность).

`GET /bookings` возвращает страницу:

```json
{
  "content": [],
  "page": 0,
  "size": 20,
  "totalElements": 0,
  "totalPages": 0
}
```

### Hotels API

| Метод | Путь | Доступ | Описание |
|---|---|---|---|
| `GET` | `/hotels` | USER/ADMIN | Список отелей |
| `POST` | `/admin/hotels` | ADMIN | Создать отель |
| `GET` | `/rooms` | USER/ADMIN | Свободные номера, фильтры `hotelId`, `startDate`, `endDate` |
| `GET` | `/rooms/recommend` | USER/ADMIN | Свободные номера по возрастанию `times_booked`, затем по id |
| `POST` | `/admin/rooms` | ADMIN | Создать номер |
| `POST` | `/rooms/{id}/confirm-availability` | INTERNAL | Временная блокировка слота |
| `POST` | `/rooms/{id}/release` | INTERNAL | Снятие блокировки, идемпотентно |

## Сага бронирования

1. `booking-service` создаёт бронь в статусе `PENDING`.
2. Вызывает `POST /rooms/{id}/confirm-availability` в `hotels-service`.
3. При успехе переводит бронь в `CONFIRMED`.
4. При ошибке переводит в `CANCELLED` и вызывает `release` для компенсации.
5. При `autoSelect` номера подбираются по `times_booked`; если выбранный номер
   уже занят (`409`), booking пробует следующий рекомендованный номер.
6. При повторной доставке с тем же `X-Request-Id` возвращается ранее созданная
   бронь. Зависшие `PENDING` при повторе возобновляются.

Устойчивость вызовов:

- таймауты Feign настраиваются через `HOTELS_*`;
- повторы с экспоненциальным backoff;
- 5xx/429 помечаются retryable;
- CircuitBreaker `hotelsService` с fallback `503`;
- `confirm`/`release` идемпотентны по `bookingId` и `requestId`.

Конкурентность:

- в `hotels-service` confirm выполняется под pessimistic lock строки номера;
- проверяется пересечение дат активных блокировок;
- уникальные ограничения `(room_id, booking_id)` и `request_id`;
- в `booking-service` уникальный `request_id` и оптимистическая блокировка
  (`@Version`) защищают от дублей и гонок.

## Безопасность

- JWT выпускается `booking-service` (`/register`, `/auth`), HMAC-SHA256.
- `booking-service` и `hotels-service` — OAuth2 Resource Server, валидируют
  подпись и срок действия токена.
- Роли `USER`/`ADMIN` проверяются на уровне URL и через `@PreAuthorize`.
- Корректные ответы: `401` при отсутствии/невалидности токена, `403` при
  недостатке прав.
- Gateway не проверяет JWT, а только маршрутизирует запросы.

## База данных

### Booking

- `users`: `id`, `username`, `password`, `role`
- `bookings`: `id`, `user_id`, `room_id`, `start_date`, `end_date`,
  `status`, `created_at`, `request_id`, `version`

### Hotels

- `hotels`: `id`, `name`, `address`
- `rooms`: `id`, `hotel_id`, `number`, `available`, `times_booked`
- `room_locks`: `id`, `room_id`, `booking_id`, `start_date`, `end_date`,
  `expires_at`, `created_at`, `request_id`

Схема создаётся Flyway при старте. Для демо используется H2 in-memory.

## OpenAPI и Swagger

Контракты лежат в сервисах:

- `booking/src/main/resources/static/openapi.yml`
- `hotels-service/src/main/resources/static/openapi.yml`

Они отдаются приложением по `/openapi.yml`, Swagger UI загружает их напрямую.
DTO запросов и ответов генерируются из контрактов OpenAPI Generator при сборке:

```bash
gradle -p booking openApiGenerate
gradle -p hotels-service openApiGenerate
```

Сгенерированные классы (`*Dto`) находятся в `build/generated/openapi` и
вручную не редактируются.

## Тестирование

```bash
gradle -p booking test
gradle -p hotels-service test
```

Покрыто:

- контекст приложений;
- регистрация, логин, доступ к защищённым endpoint'ам;
- сага: успех, компенсация, идемпотентность, autoSelect и fallback на следующий номер;
- пагинация и валидация параметров;
- availability lock: создание, конфликт пересечения, renewal, idempotent release;
- роли: `401` без токена, `403` для USER на admin-ручках;
- CircuitBreaker fallback при открытом circuit.

Тесты используют профиль `test`, H2 in-memory, отключённые Eureka и демо-сидинг.
