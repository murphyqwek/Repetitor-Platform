# Online Lesson Service

Сервис открывает комнату по занятию из расписания Education. Преподаватель начинает занятие, зачисленные ученики подключаются к общей доске и видеозвонку. Ссылка на Телемост хранится в настройках курса.

## Локальный запуск

Подготовьте `.env` и ключи по [инструкции локального запуска](../../README.md) и заполните блок `lesson` из корневого `.env.example`. Из корня репозитория:

```powershell
docker compose --profile lesson up -d --build --wait --wait-timeout 240
Invoke-RestMethod http://localhost:8083/actuator/health/readiness
```

Для ручной проверки откройте [учебный кабинет](http://localhost:8090/learn).

1. Под преподавателем откройте курс, нажмите **Настроить Телемост** и сохраните ссылку встречи. Добавьте тестового ученика в **Участники**.
2. В **Расписании** добавьте занятие на ближайшие 15 минут. Нажмите **Открыть онлайн-занятие → Начать занятие**.
3. В другом профиле браузера откройте это занятие под учеником. Попробуйте порисовать на **Общей доске** из обоих профилей.
4. Нажмите **Подключиться к видеозвонку** в обоих профилях. Для проверки альтернативного созвона нажмите **Открыть Телемост**. Доска остаётся в комнате платформы.
5. Под преподавателем нажмите **Завершить занятие**. Доска очищается, повторный вход в завершённую комнату закрыт.

Доска комнаты синхронизируется через HTTP и MongoDB. В этой версии доска одностраничная, загрузка файлов доступна на отдельном стенде предпросмотра, описанном ниже.

Профиль добавляет отдельную базу PostgreSQL, MongoDB 8.0.38 с одноузловым replica set и LiveKit 1.13.11. Используются Kafka и объектное хранилище платформы с отдельным приватным бакетом `online-lesson-private`. Порты публикуются на loopback. Для запуска Java из IDE нужны `LESSON_DB_URL`, `LESSON_DB_USER`, `LESSON_DB_PASSWORD` и `LESSON_MONGO_URI`. Для MongoDB с хоста укажите `127.0.0.1:27018`, `directConnection=true` и `replicaSet=lesson-rs`, поскольку внутри Compose узел объявляет себя как `lesson-mongo:27017`.

## Проверки

Из этого каталога с JDK 17 выполните `./gradlew.bat test bootJar` на Windows или `sh ./gradlew test bootJar` на Linux. Для интеграционных тестов поднимите профиль и передайте окружение:

| Переменная | Значение для локального стенда |
| --- | --- |
| `LESSON_INFRA_TEST` | `true` |
| `LESSON_HTTP_URL` | `http://localhost:8083` |
| `LESSON_MONGO_URI` | `mongodb://online_lesson:<password>@127.0.0.1:27018/online_lesson?directConnection=true&replicaSet=lesson-rs&serverSelectionTimeoutMS=3000` |
| `LESSON_S3_ENDPOINT` | `http://localhost:9000` |
| `LESSON_S3_ACCESS_KEY`, `LESSON_S3_SECRET_KEY`, `EDUCATION_S3_BUCKET` | Из корневого `.env`. Для старого `.env` Compose использует имена `online-lesson-local` и `education-private` по умолчанию |
| `LIVEKIT_URL` | `http://localhost:7880` |
| `LIVEKIT_API_KEY`, `LIVEKIT_API_SECRET` | Из корневого `.env` |
| `LESSON_KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` |

Проверки работают с изолированными данными и удаляют созданные объекты и комнаты. Для повторного запуска возьмите те же настройки из `.env`.

## Стенд Next.js

В `frontend` задайте `LESSON_PREVIEW_ENABLED=1` и выполните `npm run dev`. Откройте `/lesson-preview`. На стенде можно рисовать, добавить тестовое изменение без записи в историю отмены, вставить выбранную страницу локального PDF и проверить доступ к камере и микрофону. Доска и медиа открываются по отдельности.

## Сверка контрактов

- Браузерный кабинет работает с cookie-сессией и CSRF Identity. Шлюз Next.js передаёт Bearer JWT в Online Lesson, а сервис проверяет актуальный доступ к занятию запросом в Education.
- Identity уже возвращает single/batch DTO пользователей. Текущий ключ и область действия сервисного JWT предназначены для Assignment. Для Online Lesson нужны собственные credentials и scopes. В Education ещё нужны resolve/membership и execution guard. События отмены и переноса уже есть, их формат определён `ScheduleEvent` и отличается от нового Kafka envelope.
- Стенд закрепляет Excalidraw 0.18.1 (MIT), PDF.js 6.5.438 (Apache-2.0) и LiveKit JS 2.25.0 (Apache-2.0). Добавление элемента через `CaptureUpdateAction.NEVER` и рендер страницы PDF проверяются прямо в Next.js. Совместная синхронизация, ограничения устаревших медиагрантов, реальный WebRTC/TURN и инструменты формул и геометрии требуют дальнейшей реализации и проверки.
