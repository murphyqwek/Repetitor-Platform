# Настройка ключей и запуск

## Что сделать вручную

1. **Telegram.** В [@BotFather](https://t.me/BotFather) выполни `/newbot`, задай имя и username. Токен бота сохрани в `TELEGRAM_BOT_TOKEN`, username без `@` — в `NOTIFICATION_TELEGRAM_BOT_USERNAME`. Telegram создаёт ровно один токен, через который Python получает обновления и отправляет сообщения. [Документация Telegram](https://core.telegram.org/bots/tutorial)
2. **Brevo.** Зарегистрируйся на Free и добавь отправителя в настройках Senders. Для первого теста можно подтвердить свой Gmail, у получателя Brevo подставит адрес на `@brevosend.com`. Для адреса платформы подтверди её домен в разделе Domains. В кабинете открой **Settings → SMTP & API → API Keys & MCP**, создай стандартный API-ключ с разрешением на транзакционную отправку и сразу скопируй значение. Ключ сохрани в `BREVO_API_KEY`, адрес добавленного отправителя — в `BREVO_SENDER_EMAIL`. [Ключи Brevo](https://help.brevo.com/hc/en-us/articles/40159485019794-Create-and-manage-your-API-keys) · [Настройка отправителя](https://help.brevo.com/hc/en-us/articles/208836149-Create-a-new-sender-From-name-and-From-email) · [Адрес на brevosend.com](https://help.brevo.com/hc/en-us/articles/16045394674066-Troubleshooting-Domain-authentication)

## Куда положить значения

Для локального Docker Compose добавь значения в **корневой файл `Repetitor-Platform/.env` рядом с `docker-compose.yml`**. Если файла ещё нет, создай его по корневому `.env.example`. При наличии файла дополни его, сохранив текущие настройки базы и других сервисов. Корневой `.env` уже исключён из Git.

```dotenv
# Значения для запуска после реализации сервисов
TELEGRAM_BOT_TOKEN=<токен-из-BotFather>
NOTIFICATION_TELEGRAM_BOT_USERNAME=<username-бота-без-@>
BREVO_API_KEY=<ключ-из-Brevo>
BREVO_SENDER_EMAIL=<подтвержденный-адрес-отправителя>
BREVO_SENDER_NAME="Repetitor Platform"
NOTIFICATION_PUBLIC_BASE_URL=http://localhost:8090
NOTIFICATION_EMAIL_PROVIDER=brevo
NOTIFICATION_TELEGRAM_PROVIDER=bot
```

`NOTIFICATION_PUBLIC_BASE_URL` — адрес, на котором получатель может открыть страницу платформы. `http://localhost:8090` подходит для теста, если открыть письмо на компьютере, где запущен Compose. Для доступа с другого устройства задать доступный ему URL, для развёрнутой платформы использовать её HTTPS-адрес.

| Переменная | Кто получает | Назначение |
|---|---|---|
| `TELEGRAM_BOT_TOKEN` | Python `notification-telegram-bot` | Доступ к Telegram Bot API |
| `BREVO_API_KEY` | Java `notification` | Заголовок `api-key` при вызове `POST https://api.brevo.com/v3/smtp/email` |
| `BREVO_SENDER_EMAIL`, `BREVO_SENDER_NAME` | Java | Поле отправителя письма |
| `NOTIFICATION_TELEGRAM_BOT_USERNAME`, `NOTIFICATION_PUBLIC_BASE_URL` | Java | Ссылка на бота и ссылки на платформу |
| `NOTIFICATION_SERVICE_URL` | Python | Адрес Java, в Compose `http://notification:8080` |
| `NOTIFICATION_TELEGRAM_BOT_URL` | Java | Адрес Python, в Compose `http://notification-telegram-bot:8000` |
| `NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY`, `NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY` | Java и Python | Два отдельных Base64 ключа HS256 для внутренних вызовов |
| `NOTIFICATION_IDENTITY_SIGNING_KEY`, `NOTIFICATION_EDUCATION_SIGNING_KEY` | Java и соответствующий API Identity/Education | Подпись токена для запросов получателей и состояния пользователя |
| `NOTIFICATION_CHALLENGE_HMAC_KEY`, `NOTIFICATION_EMAIL_TOKEN_ENCRYPTION_KEY` | Java | Два отдельных Base64 ключа для дайджестов и шифрования временного email-токена |
| `NOTIFICATION_DB_USER`, `NOTIFICATION_DB_PASSWORD` | Java и отдельная база Notification | Реквизиты локальной БД |
| `NOTIFICATION_ASSIGNMENT_SIGNING_KEY` | Java и Assignment | Добавить вместе с реальным этапом интеграции Assignment |

Внутренние 32-байтные ключи генерируй отдельно друг от друга командой `openssl rand -base64 32`. Это локальные реквизиты проекта. Внешние ключи приходят из BotFather и Brevo. Compose должен явно передавать каждой службе только используемые ей переменные. В `.env.example` и документах оставить пустые значения или примеры. Для развёрнутого окружения задать те же имена в хранилище секретов или приватных переменных окружения. Если значение попало в Git или лог, перевыпустить его у провайдера и обновить контейнеры.

## Режимы

- Java работает с `NOTIFICATION_EMAIL_PROVIDER=disabled|fake|brevo` и `NOTIFICATION_TELEGRAM_PROVIDER=disabled|fake|bot`. По умолчанию внешние каналы выключены на уровне конфигурации. Это не меняет переключатели в базе. При временной недоступности настроенного канала применяются правила очереди.
- Режим fake доступен в локальных тестах через внедряемый провайдер и не обращается к внешним системам. С включённым реальным режимом отсутствие обязательного ключа должно быть заметно при проверке конфигурации сервиса.
- Python-бот включается профилем Compose `notification-telegram`. Команды ниже предназначены для запуска после реализации этапов плана.

```sh
docker compose --profile notification-telegram up -d --build
docker compose --profile notification-telegram ps
```

Для отдельного локального запуска Python устанавливают те же переменные в окружении его процесса и следуют [инструкции бота](telegram-bot.md#запуск-python-сервиса). Простое наличие `.env` в корне автоматически учитывается Docker Compose. Для запуска Python вручную передай выбранные переменные через настройки IDE или окружение оболочки.

## Ручная проверка

1. Открыть профиль тестового аккаунта. Запросить привязку на свою почту. В журнале транзакционных писем Brevo проверить статус и открыть ссылку. Проверить, что Email включился автоматически, а повтор отправки подтверждения недоступен.
2. Получить код Telegram в профиле. Открыть личный чат своего бота, нажать Start и отправить код. После обновления страницы убедиться, что Telegram включён.
3. Перенести или отменить тестовое занятие для курса с этим тестовым учеником. Проверить оба канала, выключить один в профиле и повторить с другим тестовым событием.

Лимит Brevo Free — 300 писем за сутки на аккаунт. Письмо подтверждения и обычное уведомление тратят один лимит. При исчерпании квоты Brevo может поставить принятое транзакционное письмо в собственную очередь, а срок ссылки всё равно считается от нашего запроса. Для подтверждённого превышения квоты использовать отложенный статус или завершать задание по сроку. Ответ `201` не трактовать как попадание письма во входящие. [Условия Free](https://help.brevo.com/hc/en-us/articles/208580669-FAQs-What-are-the-limits-of-the-Free-plan) · [API отправки](https://developers.brevo.com/reference/send-transac-email)
