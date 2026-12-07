# Telegram Bot · Python

## Компонент

Отдельный проект `services/notification-telegram-bot` на Python 3.12. Использовать aiogram 3 для Bot API и FastAPI для внутренних маршрутов. Зафиксировать версии зависимостей. Один процесс запускает HTTP-приложение на внутреннем порту 8000 и регистрирует long polling в lifespan. Для polling используется один экземпляр на токен, с одинаковым правилом для локального запуска и Compose.

Минимальная структура проекта

```text
services/notification-telegram-bot/
  Dockerfile
  pyproject.toml
  app/
    main.py
    settings.py
    handlers.py
    notification_client.py
    messaging.py
  tests/
```

Сервис поднимается с валидным `TELEGRAM_BOT_TOKEN`. `GET /health/live` проверяет процесс, а `GET /health/ready` становится доступным после успешного `getUpdates`. Если запрос обновлений завершился ошибкой, readiness возвращает `503`, пока Telegram снова не примет запрос. Сетевые сбои обрабатываются с задержкой между попытками. При остановке закрываются HTTP-сессии Telegram и Java. Для Java клиент ждёт соединения до 2 секунд и применяет таймаут 4 секунды к чтению, записи и получению соединения из пула.

## Входящие сообщения

1. /start и /help в личном чате объясняют, где получить код. Групповые и канальные сообщения не участвуют в привязке.
2. Принимать обычное текстовое сообщение в формате кода, убрать пробелы по краям, привести буквы к верхнему регистру и нормализовать разделитель. Бот получает `chatId` только из приватного update.
3. Вызвать `POST /internal/v1/notifications/telegram/confirm` с service JWT. При успехе ответить «Telegram привязан. Настройки уведомлений доступны в профиле». Отдельно обработать недействительный код, занятый чат и временную ошибку.
4. При временной ошибке Java пользователь может повторно отправить действующий код. Успешный повтор из того же чата сохраняет настройку переключателя. Python принимает до пяти проверок в минуту на чат. Java принимает до 120 проверок в минуту на экземпляр сервиса. Попытки одного чата не расходуют лимит другого чата в Python.

## Исходящие сообщения

Java вызывает `POST /internal/v1/telegram/messages` с `deliveryId`, `chatId`, `text`. Python проверяет service JWT и тело, затем вызывает `Bot.send_message` с отключёнными предпросмотрами ссылок, без `parse_mode` и с текстом в пределах лимита Bot API. Длинный текст заранее сокращает Java-шаблон с сохранением ссылки.

| Случай | Внутренний результат | Действие Java |
|---|---|---|
| Telegram принял сообщение | `200 {"providerMessageId":"123"}` | `ACCEPTED` |
| Telegram вернул flood control | `429 TELEGRAM_RATE_LIMIT`, `Retry-After` | Отложить попытку |
| Подтверждённый сбой до внешней отправки | `503 TELEGRAM_UNAVAILABLE` | Отложить попытку |
| Чат не найден, пользователь заблокировал бота, тело отвергнуто | `422 TELEGRAM_RECIPIENT_UNAVAILABLE` или `TELEGRAM_MESSAGE_REJECTED` | `FAILED` и диагностика |
| Сервисный JWT отсутствует, недействителен или имеет неверный scope | `401 TELEGRAM_UNAUTHENTICATED` или `403 TELEGRAM_FORBIDDEN` | `FAILED TELEGRAM_AUTH_REJECTED` |
| Таймаут после отправки запроса или иной неопределённый исход | `502 TELEGRAM_SEND_UNKNOWN` | `UNKNOWN` |

Если Java теряет HTTP-ответ бота после запроса, исход также UNKNOWN. `deliveryId` нужен для корреляции. Java ждёт соединения до 2 секунд и ответа до 15 секунд, Python ждёт ответа Telegram до 10 секунд. Бот выполняет одну попытку отправки на запрос. Подписку на события и постановку задач в очередь подключат следующие этапы.

## Запуск Python-сервиса

Заполни ключи по [инструкции настройки](configuration.md) и запусти `docker compose --profile notification-telegram up -d --build notification notification-telegram-bot` из корня репозитория. Для привязки получи код вызовом `POST /api/v1/notifications/me/channels/telegram/binding` в Java с JWT пользователя, затем отправь код в личный чат бота. Состояние канала можно проверить через `GET /api/v1/notifications/me/channels` с тем же JWT. Панель профиля появится на этапе 5.

Для локального запуска установи Python 3.12 и передай токен процессу по [инструкции настройки](configuration.md).

```sh
cd services/notification-telegram-bot
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install -e '.[test]'
python -m pytest
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000 --workers 1
```

Одновременно запускай ровно один poller с конкретным токеном. При локальном запуске обоих процессов Java обращается к Python по `NOTIFICATION_TELEGRAM_BOT_URL=http://127.0.0.1:8000`, а Python к Java по `NOTIFICATION_SERVICE_URL`. Для двух контейнеров используются DNS-имена Compose.

Документация: [регистрация бота](https://core.telegram.org/bots/tutorial), [Bot API](https://core.telegram.org/bots/api), [aiogram long polling](https://docs.aiogram.dev/en/latest/dispatcher/long_polling.html).
