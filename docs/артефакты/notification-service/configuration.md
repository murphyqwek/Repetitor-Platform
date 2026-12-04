# Настройка ключей и запуск

## Что сделать вручную

1. **Telegram.** В [@BotFather](https://t.me/BotFather) выполни `/newbot`, задай имя и username. Токен бота сохрани в `TELEGRAM_BOT_TOKEN`, username без `@` — в `NOTIFICATION_TELEGRAM_BOT_USERNAME`. Telegram создаёт ровно один токен, через который Python получает обновления и отправляет сообщения. [Документация Telegram](https://core.telegram.org/bots/tutorial)
2. **Brevo.** Зарегистрируйся на Free и добавь отправителя в настройках Senders. Для первого теста можно подтвердить свой Gmail, у получателя Brevo подставит адрес на `@brevosend.com`. Для адреса платформы подтверди её домен в разделе Domains. В кабинете открой **Settings → SMTP & API → API Keys & MCP**, создай стандартный API-ключ с разрешением на транзакционную отправку и сразу скопируй значение. Ключ сохрани в `BREVO_API_KEY`, адрес добавленного отправителя — в `BREVO_SENDER_EMAIL`. [Ключи Brevo](https://help.brevo.com/hc/en-us/articles/40159485019794-Create-and-manage-your-API-keys) · [Настройка отправителя](https://help.brevo.com/hc/en-us/articles/208836149-Create-a-new-sender-From-name-and-From-email) · [Адрес на brevosend.com](https://help.brevo.com/hc/en-us/articles/16045394674066-Troubleshooting-Domain-authentication)

## Куда положить значения

Для локального Docker Compose добавь значения в **корневой файл `Repetitor-Platform/.env` рядом с `docker-compose.yml`**. Если файла ещё нет, создай его по корневому `.env.example`. При наличии файла дополни его, сохранив текущие настройки базы и других сервисов. Корневой `.env` уже исключён из Git.

Для первого запуска нужны также общие реквизиты проекта и пара JWT-ключей в `.local-docker`. [Локальный запуск Docker](../../../README.md#локальный-запуск-docker)

```dotenv
# Значения для запуска с Brevo и Telegram
TELEGRAM_BOT_TOKEN=<токен-из-BotFather>
NOTIFICATION_TELEGRAM_BOT_USERNAME=<username-бота-без-@>
BREVO_API_KEY=<ключ-из-Brevo>
BREVO_SENDER_EMAIL=<подтвержденный-адрес-отправителя>
BREVO_SENDER_NAME="Repetitor Platform"
NOTIFICATION_PUBLIC_BASE_URL=http://localhost:8090
NOTIFICATION_EMAIL_PROVIDER=brevo
NOTIFICATION_TELEGRAM_PROVIDER=bot

# Локальная база Notification
NOTIFICATION_DB_PASSWORD=<новый-пароль-для-базы-notification>

# Отдельный результат openssl rand -base64 32 для каждой переменной
NOTIFICATION_IDENTITY_SIGNING_KEY=<ключ-обмена-с-Identity>
NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY=<ключ-запросов-бота-к-Java>
NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY=<ключ-запросов-Java-к-боту>
NOTIFICATION_CHALLENGE_HMAC_KEY=<ключ-дайджеста-привязок>
NOTIFICATION_EMAIL_TOKEN_ENCRYPTION_KEY=<ключ-шифрования-email-токена>

# Для проверки уведомлений о расписании
NOTIFICATION_EDUCATION_ENABLED=true
NOTIFICATION_EDUCATION_SIGNING_KEY=<отдельный-ключ-обмена-с-Education>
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
| `NOTIFICATION_ASSIGNMENT_SIGNING_KEY` | Java и будущий API Assignment | Отдельный Base64 ключ HS256 для проверки актуальности напоминаний |

Внутренние 32-байтные ключи генерируй отдельно друг от друга командой `openssl rand -base64 32`. Это локальные реквизиты проекта. Внешние ключи приходят из BotFather и Brevo. Compose должен явно передавать каждой службе только используемые ей переменные. В `.env.example` и документах оставить пустые значения или примеры. Для развёрнутого окружения задать те же имена в хранилище секретов или приватных переменных окружения. Если значение попало в Git или лог, перевыпустить его у провайдера и обновить контейнеры.

## Режимы

Для запуска Java без внешней доставки заполни `NOTIFICATION_DB_PASSWORD` и используй `docker compose --profile notification up -d --build`. Для проверки REST заполни `NOTIFICATION_IDENTITY_SIGNING_KEY`. Режим `fake` позволяет создавать тестовые заявки без реальной отправки. Для существующей сессии обнови access token через повторный вход, чтобы Identity выпустил токен с аудиторией Notification.

- Значения `NOTIFICATION_TELEGRAM_PROVIDER` — `disabled`, `fake` и `bot`. Режим `bot` включает привязку и адаптер отправки Java.
- Для email доступны `disabled`, `fake` и `brevo`. В режиме `brevo` Java запускает воркер писем подтверждения. Укажи `BREVO_API_KEY`, `BREVO_SENDER_EMAIL` и `NOTIFICATION_PUBLIC_BASE_URL`. Для создания и подтверждения заявок также нужны ключи Identity, HMAC и шифрования email-токена. В режиме `fake` тесты запускают воркер явно, принятые письма получают диагностический ID с префиксом `fake-`.
- Для Telegram задай `NOTIFICATION_TELEGRAM_PROVIDER=bot`, `TELEGRAM_BOT_TOKEN`, username в `NOTIFICATION_TELEGRAM_BOT_USERNAME`, ключи `NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY` и `NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY`, а также `NOTIFICATION_CHALLENGE_HMAC_KEY` и `NOTIFICATION_IDENTITY_SIGNING_KEY`. При включённой подписке Education бот доставляет уведомления по событиям расписания.
- Обе службы доступны по внутренним DNS-именам Compose. Для проверки только команд `/start` и `/help` можно запустить один контейнер бота с `TELEGRAM_BOT_TOKEN` и пустыми ключами межсервисного обмена.

Для проверки из интерфейса запусти проект вместе с каналами.

```sh
docker compose --profile notification-telegram up -d --build
docker compose --profile notification-telegram ps notification notification-telegram-bot frontend
```

Для проверки только Email достаточно профиля `notification`. В нём Python-бот не запускается.

Для отдельного локального запуска Python устанавливают те же переменные в окружении его процесса и следуют [инструкции бота](telegram-bot.md#запуск-python-сервиса). Простое наличие `.env` в корне автоматически учитывается Docker Compose. Для запуска Python вручную передай выбранные переменные через настройки IDE или окружение оболочки.

## Подписка на расписание Education

Добавь в корневой `.env` сгенерированный ключ `NOTIFICATION_EDUCATION_SIGNING_KEY` и включи `NOTIFICATION_EDUCATION_ENABLED=true`. Для проверки статуса учеников нужен также `NOTIFICATION_IDENTITY_SIGNING_KEY`. Подними Compose с профилем своего канала командой `docker compose --profile notification-telegram up -d --build` или `docker compose --profile notification up -d --build` при использовании только email.

| Переменная | Значение по умолчанию | Назначение |
|---|---|---|
| `NOTIFICATION_EDUCATION_ENABLED` | `false` | Включает consumer расписания и обработку очереди событий |
| `EDUCATION_SCHEDULE_TOPIC` | `education.schedule.v1` | Общий topic для Education и Notification |
| `NOTIFICATION_EDUCATION_GROUP_ID` | `notification-education-v1` | Группа всех экземпляров Notification, обрабатывающих расписание |
| `NOTIFICATION_EDUCATION_OFFSET_RESET` | `latest` | Начальная позиция новой группы. Для воспроизведения истории в тестовом окружении можно задать `earliest` |
| `NOTIFICATION_DISPLAY_ZONE` | `Europe/Moscow` | Часовой пояс времени занятий в сообщениях |
| `NOTIFICATION_INBOX_RETENTION_DAYS` | `30` | Срок хранения записей дедупликации. Увеличь, если окно ретеншена или replay Kafka длиннее |

Compose создаёт топик расписания перед стартом Notification, когда подписка включена. При запуске Java вне Compose создай топик заранее и укажи доступные процессу адреса Education и Kafka. В Compose используются `NOTIFICATION_EDUCATION_URL=http://education:8080` и `NOTIFICATION_KAFKA_BOOTSTRAP_SERVERS=kafka:29092`. Режим `fake` у канала сохраняет результат доставки с диагностическим ID `fake-…` без внешнего запроса.

## События Assignment

Для обычного запуска до появления публикатора и API проверки напоминаний оставь `NOTIFICATION_ASSIGNMENT_ENABLED=false`. В изолированном стенде подписку можно включить с событиями из контрактных примеров, режимом `fake` у каналов и подменой API напоминаний. Identity предоставляет список активных администраторов по тому же ключу межсервисного обмена, который используется для проверки пользователей. Маршрут списка требует отдельный scope `notification:admins:read`.

| Переменная | Значение по умолчанию | Назначение |
|---|---|---|
| `NOTIFICATION_ASSIGNMENT_ENABLED` | `false` | Включает consumer и обработку очереди событий Assignment |
| `NOTIFICATION_ASSIGNMENT_SIGNING_KEY` | пусто | Обязательный при включённой подписке 32-байтный ключ в Base64 |
| `NOTIFICATION_ASSIGNMENT_URL` | `http://assignment:8080` в Compose | Адрес API проверки напоминаний |
| `ASSIGNMENT_EVENTS_TOPIC` | `assignment.events.v1` | Топик событий Assignment |
| `NOTIFICATION_ASSIGNMENT_GROUP_ID` | `notification-assignment-v1` | Отдельная группа consumer |
| `NOTIFICATION_ASSIGNMENT_OFFSET_RESET` | `latest` | Начальная позиция новой группы. Для воспроизведения тестовых событий можно задать `earliest` |

Compose создаёт топик при включённой подписке. Временная недоступность API проверки откладывает напоминание в пределах его срока действия. Другие события Assignment используют актуальные роли и блокировки из Identity.

## Ручная проверка

Панель настроек доступна в разделе «Профиль» страницы `/account`. В Compose фронтенд использует `NOTIFICATION_API_URL=http://notification:8080`. Для запуска Next.js вне Compose укажи адрес Notification в `frontend/.env.local`. Например, при локальном запуске Java на порту 8084 подойдёт `http://127.0.0.1:8084`.

1. Открыть профиль тестового аккаунта. Запросить привязку на свою почту. Проверить, что появился таймер, а письмо есть в журнале транзакционных писем Brevo. Открыть ссылку из письма и проверить результат на странице подтверждения. Вернуться в профиль и убедиться, что Email включился автоматически и доступна кнопка выключения.
2. Получить код Telegram в профиле. Открыть личный чат своего бота, нажать Start и отправить код. Вернуться на вкладку профиля или нажать «Проверить привязку» и убедиться, что Telegram включён.
3. Включить подписку Education и дождаться назначения партиций группе. По умолчанию группу можно проверить командой ниже. Перенести и отменить тестовое занятие, затем остановить серию для курса с этим учеником. Проверить оба канала и ссылку на расписание. Выключить один канал в профиле и повторить с другим тестовым занятием.

```sh
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server kafka:29092 --group notification-education-v1 --describe
```

Лимит Brevo Free — 300 писем за сутки на аккаунт. Письмо подтверждения и обычное уведомление тратят один лимит. При исчерпании квоты Brevo может поставить принятое транзакционное письмо в собственную очередь, а срок ссылки всё равно считается от нашего запроса. Ответ `201` означает принятие письма провайдером. При отказе из-за лимита воркер учитывает заголовки Brevo и повторяет запрос только пока действует ссылка. При явно исчерпанной квоте минимальная задержка составляет 15 минут. [Условия Free](https://help.brevo.com/hc/en-us/articles/208580669-FAQs-What-are-the-limits-of-the-Free-plan) · [Лимиты API](https://developers.brevo.com/docs/limit-headers) · [API отправки](https://developers.brevo.com/reference/send-transac-email)
