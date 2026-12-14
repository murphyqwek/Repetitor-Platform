# Локальный запуск Docker

Нужен Docker Compose 2.30+ с Linux-контейнерами. При первом запуске из корня проекта:

1. Создайте `.env` по корневому `.env.example` и заполните пароли и ключи. Для ключей, помеченных как Base64, генерируйте отдельные значения командой `openssl rand -base64 32`. Блок `lesson` нужен только для профиля онлайн-уроков.
2. Если ключей ещё нет, создайте каталог `.local-docker` и сгенерируйте в нём пару JWT-ключей с помощью OpenSSL.

   ```sh
   mkdir -p .local-docker
   openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out .local-docker/jwt_private.pem
   openssl pkey -in .local-docker/jwt_private.pem -pubout -out .local-docker/jwt_public.pem
   ```

   На Linux ограничьте доступ к каталогу командой `chmod 700 .local-docker` и разрешите контейнерам читать файлы ключей командой `chmod 644 .local-docker/jwt_private.pem .local-docker/jwt_public.pem`.

С готовыми `.env` и ключами запустите `docker compose up` из корня. В Docker Desktop проект отображается как `repetitor-platform`. Откройте [платформу](http://localhost:8090). API Identity, Education и Assignment доступны на портах 8080, 8081 и 8082.

Чтобы запустить платформу вместе с видеозвонками, используйте `node Docker/local/lesson/up.mjs` с Node.js 22+. Скрипт определит IPv4-адрес для WebRTC. [Локальный запуск онлайн-занятий](services/online-lesson-service/README.md#локальный-запуск)

Если вы переходите со старого проекта `tutor-platform-local`, остановите его и добавьте `REPETITOR_VOLUME_PREFIX=tutor-platform-local` и `REPETITOR_EXTERNAL_VOLUMES=true` в локальный `.env`, чтобы новый проект подключил существующие тома.

При существующем `.env` сохраняйте пароли уже инициализированных БД и MinIO. Если каких-то переменных не хватает, сверяйтесь с `.env.example`. При переходе с отдельно запущенного Identity войдите заново.

Для проверки состояния и остановки сервисов используйте `docker compose ps -a` и `docker compose down`. Данные остаются в именованных томах. Основные образы собираются из корневого `Dockerfile`. У Telegram-бота отдельный Dockerfile и профиль запуска. [Инструкция для бота](docs/артефакты/notification-service/telegram-bot.md#запуск-python-сервиса)

## Сквозная проверка

Запустите `node tests/e2e.mjs` из корня проекта. Нужны Node.js 22+ и Docker Compose 2.30+. Скрипт создаёт временную пару JWT-ключей.

Скрипт собирает образы, поднимает отдельный проект с пустыми томами и открывает шлюз на случайном порту localhost. Пароли и ключи сервисов генерируются на время прогона. После проверки скрипт удаляет тестовые контейнеры, сеть и тома. Для повторного запуска с готовыми образами используйте `node tests/e2e.mjs --no-build`.

Проверка проходит через Nginx и Next.js по HTTP. Она охватывает регистрацию по приглашениям, зачисление, права на курс, расписание, оба чата, библиотеку, комнату урока, общую доску, выдачу заданий, экзамен, автоматическую и ручную оценку, обработку событий и блокировку. Отправка писем и сообщений в Telegram отключена. Для проверки взаимодействия с интерфейсом запустите `npm test` в `frontend`.
