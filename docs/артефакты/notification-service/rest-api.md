# REST и интеграция профиля

## Публичный API

Префикс `/api/v1/notifications` обслуживается точечными маршрутами Next.js в `frontend/src/app/api/v1/notifications`. Маршрут по умолчанию для остальных API остаётся в Identity. Авторизованные операции используют тот же механизм session/CSRF, что и шлюз Education. Java определяет владельца по `sub` пользовательского JWT. Ошибки сервиса возвращаются как `application/problem+json` со стабильным `code`. Ответы с настройками или привязкой используют `Cache-Control: no-store`.

| Метод и путь | Request | Успех |
|---|---|---|
| `GET /api/v1/notifications/me/channels` | — | `200`, независимые состояния `email` и `telegram` |
| `POST /api/v1/notifications/me/channels/email/binding` | `{"email":"student@example.org"}` | `202`, `{"status":"PENDING","expiresAt":"…","nextRequestAt":"…","maskedEmail":"s***@example.org"}` |
| `POST /api/v1/notifications/me/channels/telegram/binding` | Без тела | `201`, `{"code":"7VK2M-P4QDX","expiresAt":"…","botUrl":"https://t.me/ExampleBot"}` |
| `PATCH /api/v1/notifications/me/channels/{channel}` | `{"enabled":false}`; path value `email` или `telegram` | `200`, фактическое состояние изменённого канала. Та же операция пригодна для повторных запросов. |
| `POST /api/v1/notifications/email/confirm` | `{"token":"…"}` | `200`, `{"status":"CONFIRMED"}`. Действующая ссылка — полномочие на подтверждение адреса, форма входа не требуется. |

```json
{
  "email": {
    "bindingStatus": "PENDING",
    "enabled": false,
    "maskedEmail": "s***@example.org",
    "expiresAt": "2026-12-03T11:00:00Z",
    "nextRequestAt": "2026-12-03T09:05:00Z"
  },
  "telegram": {
    "bindingStatus": "BOUND",
    "enabled": true,
    "expiresAt": null,
    "botUrl": "https://t.me/ExampleBot"
  }
}
```

`bindingStatus` возвращает `UNBOUND`, `PENDING` или `BOUND`. `expiresAt` задан только для активной заявки. `nextRequestAt` для email задан, пока идёт кулдаун. Для непривязанного канала `enabled=false`. `maskedEmail` показывает подтверждённый или ожидающий подтверждения адрес, иначе `null`.

| HTTP | code | Условие |
|---|---|---|
| `400` | `VALIDATION_ERROR` | Неверное тело, неизвестный канал или формат адреса/токена |
| `401`, `403` | `UNAUTHENTICATED`, `FORBIDDEN` | Нет подходящего JWT, текущий пользователь заблокирован либо нет полномочий |
| `409` | `CHANNEL_NOT_BOUND` | Попытка изменить переключатель без привязки |
| `409` | `CHANNEL_ALREADY_BOUND` | Попытка создать заявку для уже привязанного канала |
| `409` | `CONTACT_ALREADY_USED` | После проверки токена подтверждённый email занят. Ответ без сведений о владельце. |
| `410` | `BINDING_UNAVAILABLE` | Корректно оформленная ссылка неизвестна, истекла или была заменена |
| `429` | `EMAIL_BINDING_COOLDOWN` | Прошло меньше 5 минут после принятого запроса. `Retry-After` содержит целое число секунд, проблема содержит `nextRequestAt`. |
| `503` | `CHANNEL_TEMPORARILY_UNAVAILABLE` | Канал не настроен в окружении или обязательная внутренняя зависимость недоступна |

Уже использованный и ещё действующий email-токен при повторном подтверждении возвращает `CONFIRMED` без изменения переключателя. Лимит относится к принятым пользовательским запросам. Состояние почты от Brevo может измениться уже после `202`.

### Интерфейс

- Панель «Уведомления» открывается на текущей странице профиля в `frontend/src/account/Account.tsx`. Каналы показывают состояние независимо.
- Email: форма запроса и замены неподтверждённого адреса, таймер по `nextRequestAt`, сообщение «Письмо поставлено в очередь». Во время запроса кнопка недоступна. После достижения указанного времени пользователь может запросить письмо вручную.
- Telegram: «Получить код», отображение и копирование кода, «Открыть бота». После возвращения из бота обновлять состояние при фокусе окна или по явному действию «Проверить привязку». Серверное состояние используется для отображения результата.
- У привязанного канала отображать кнопку «Выключить уведомления» или «Включить уведомления». Заблокировать кнопку до ответа PATCH, при ошибке показать её и сохранить последнее подтверждённое состояние.
- Email-ссылка имеет вид `{NOTIFICATION_PUBLIC_BASE_URL}/notifications/email/confirm#token=…`. Страница получает фрагмент, удаляет его из адресной строки и выполняет POST того же origin. GET и HEAD этой страницы не меняют состояние. Страница не загружает стороннюю аналитику, использует `Referrer-Policy: no-referrer` и показывает результат. Публичный Next-маршрут подтверждения пересылает только тело запроса, без пользовательского cookie/JWT.

## Внутренние API

Для внутренних маршрутов используются сервисные JWT с отдельным ключом для каждой пары сервисов.

| Направление | Метод и путь | Контракт |
|---|---|---|
| Python → Notification | `POST /internal/v1/notifications/telegram/confirm` | Scope `telegram:confirm`. `{"code":"7VK2M-P4QDX","chatId":123456789}`. `200` CONFIRMED для первого подтверждения и повтора того же кода из того же чата в срок. `410` для недоступного кода, `409` для занятого чата без сведений о владельце, `429 TELEGRAM_BINDING_RATE_LIMIT` при превышении лимита Java. Проверка формата chat ID и кода на стороне Java. |
| Notification → Python | `POST /internal/v1/telegram/messages` | Scope `telegram:send`. `{"deliveryId":"uuid","chatId":123456789,"text":"…"}`. `200` с `providerMessageId` или типизированная ошибка согласно [telegram-bot.md](telegram-bot.md). |
| Notification → Education | `POST /internal/v1/notifications/education/recipients` | Scope `notification:recipients:read`. DTO `{courseId, cursor?, limit?, onlyStudentIds?}`. Стандартный режим постранично возвращает `{studentIds,nextCursor}`. Точечный режим с `onlyStudentIds` возвращает пересечение с текущим составом, максимум 100 ID за запрос, без cursor. Если курс недоступен для текущего расписания, ответ `404 COURSE_NOT_FOUND`. |
| Notification → Identity | `GET /internal/v1/notifications/identity/users/{id}` | Реализован в этапе 1. Scope `users:read`. Возвращает `{id,blocked}` для проверки профиля и подтверждения привязки. |
| Notification → Identity | `POST /internal/v1/users/batch` | Существующий DTO `{userIds}` и ответ `{users,missingUserIds}` по 500 ID. Метод принимает сервисные токены Assignment и Notification со scope `users:read`. |
| Notification → Identity | `GET /internal/v1/notifications/identity/active-admins?after={cursor}` | Scope `notification:admins:read`. Для `TaskImportFailed` возвращает до 100 UUID незаблокированных администраторов в `{userIds,nextCursor}`. Для первой страницы `after` опускают. Перед отправкой роль и блокировка повторно проверяются через batch. |
| Notification → Assignment | `POST /internal/v1/notifications/assignment/reminder-validity` | Клиент Notification использует scope `notification:reminder:read`. `{submissionId,studentId,deadlineRevision}` → `{eligible,effectiveDeadlineAt}`. Провайдер Assignment должен возвращать `eligible:false` для отсутствующей или терминальной работы. Пока маршрут отсутствует, клиент откладывает отправку напоминания. |

Education переиспользует собственный запрос актуального состава и порядок курсорной пагинации. Identity отдаёт только существующих пользователей. Проверять актуальный статус пользователя через Identity при обработке профиля и при подтверждении привязки. Получателя перепроверять перед фактической отправкой. Внутренние ошибки авторизации возвращаются как `401/403`, ошибки зависимостей доступны для отложенного повтора в очереди.

Новые service JWT по аналогии с проектом используют HS256, Base64 ключ 32 байта и короткий срок (60 секунд). Валидировать подпись, `iss`, `sub`, точную `aud`, обязательные `iat` и `exp`, нужный scope. Для Python↔Java используются `rp-notification-telegram-bot` → `notification-service` и `rp-notification` → `notification-telegram-bot`. У Java-вызовов Identity и Education отдельные пары ключей. Изменения в Identity и Education должны сохранять действующую аутентификацию Assignment.
