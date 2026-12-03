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

Для исходящих вызовов в Java использовать асинхронный HTTP-клиент с ограниченным timeout. Сервис поднимается только с валидной локальной конфигурацией. `GET /health/live` проверяет процесс, `GET /health/ready` проверяет запуск приложения и polling. Свежий сетевой сбой Telegram обрабатывается backoff aiogram. Отсутствие токена или постоянный конфликт polling видны в health и журнале без реквизитов. При остановке отменить polling и закрыть обе HTTP-сессии.

## Входящие сообщения

1. /start и /help в личном чате объясняют, где получить код. Групповые и канальные сообщения не участвуют в привязке.
2. Принимать обычное текстовое сообщение в формате кода, убрать пробелы по краям, привести буквы к верхнему регистру и нормализовать разделитель. Бот получает `chatId` только из приватного update.
3. Вызвать `POST /internal/v1/notifications/telegram/confirm` с service JWT. При успехе ответить «Telegram привязан. Настройки уведомлений доступны в профиле». Отдельно обработать недействительный код, занятый чат и временную ошибку.
4. При временной ошибке Java пользователь может повторно отправить тот же код. Успешный повтор из того же чата не меняет переключатель. Ограничить частоту проверки по chat ID на стороне Python и общий поток запросов на внутреннем маршруте Java. В тестах обеспечить, что исчерпанный лимит одного чата не блокирует другие.

## Исходящие сообщения

Java вызывает `POST /internal/v1/telegram/messages` с `deliveryId`, `chatId`, `text`. Python проверяет service JWT и тело, затем вызывает `Bot.send_message` с отключёнными предпросмотрами ссылок, без `parse_mode` и с текстом в пределах лимита Bot API. Длинный текст заранее сокращает Java-шаблон с сохранением ссылки.

| Случай | Внутренний результат | Действие Java |
|---|---|---|
| Telegram принял сообщение | `200 {"providerMessageId":"123"}` | `ACCEPTED` |
| Telegram вернул flood control | `429 TELEGRAM_RATE_LIMIT`, `Retry-After` | Отложить попытку |
| Подтверждённый сбой до внешней отправки | `503 TELEGRAM_UNAVAILABLE` | Отложить попытку |
| Чат не найден, пользователь заблокировал бота, тело отвергнуто | `422 TELEGRAM_RECIPIENT_UNAVAILABLE` или `TELEGRAM_MESSAGE_REJECTED` | `FAILED` и диагностика |
| Таймаут после отправки запроса или иной неопределённый исход | `502 TELEGRAM_SEND_UNKNOWN` | `UNKNOWN` |

Если Java теряет HTTP-ответ бота после запроса, исход также UNKNOWN. `deliveryId` нужен для корреляции. Бот не хранит отдельную очередь доставки и не повторяет отправку самостоятельно.

## Запуск Python-сервиса

Это команды для этапа, когда файлы бота уже реализованы. На машине разработчика нужен Python 3.12. Экспортировать переменные по [инструкции настройки](configuration.md), указав доступный Java endpoint в `NOTIFICATION_SERVICE_URL`. Предпочтительно запустить бота в Compose, чтобы внутренние маршруты оставались приватными. Для локального Python-режима временно открыть порт Java только на loopback либо запустить сам Notification на машине.

```sh
cd services/notification-telegram-bot
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install -e '.[test]'
python -m pytest
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Для реальной отправки в таком режиме Java должен видеть адрес Python. При запуске обоих процессов на машине `NOTIFICATION_TELEGRAM_BOT_URL=http://127.0.0.1:8000`. Для двух контейнеров использовать DNS-имя Compose. Одновременно запускать ровно один poller с конкретным токеном.

Документация: [регистрация бота](https://core.telegram.org/bots/tutorial), [Bot API](https://core.telegram.org/bots/api), [aiogram long polling](https://docs.aiogram.dev/en/latest/dispatcher/long_polling.html).
