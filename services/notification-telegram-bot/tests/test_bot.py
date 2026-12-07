import asyncio
import json
import time
from threading import Event

import httpx
import jwt
from aiogram.client.session.base import BaseSession
from aiogram.exceptions import TelegramConflictError, TelegramNetworkError, TelegramRetryAfter
from aiogram.methods import GetMe, GetUpdates, SendMessage
from aiogram.types import Message, Update, User
from fastapi.testclient import TestClient

from app.handlers import BINDING_UNAVAILABLE, INSTRUCTIONS
from app.main import create_app
from app.settings import Settings


TEST_TOKEN = "123456789:dummy_bot_token"
BOT_USER = User(id=123456789, is_bot=True, first_name="Test", username="test_notifications_bot")
BOT_TO_JAVA = b"b" * 32
JAVA_TO_BOT = b"j" * 32
INTEGRATED_SETTINGS = Settings(TEST_TOKEN, "http://notification:8080", BOT_TO_JAVA, JAVA_TO_BOT)


def incoming(update_id: int, text: str, chat_id: int = 123, chat_type: str = "private") -> Update:
    return Update.model_validate({
        "update_id": update_id,
        "message": {
            "message_id": update_id,
            "date": 1796292000,
            "chat": {"id": chat_id, "type": chat_type},
            "text": text,
        },
    })


class StubBotApi(BaseSession):
    def __init__(self, updates: list[Update], *, conflict: bool = False):
        super().__init__()
        self.updates: list[Update] | None = updates
        self.conflict = conflict
        self.polling = Event()
        self.sent: list[SendMessage] = []
        self.send_failure = None
        self.closed = False
        self.cancelled = False

    async def close(self) -> None:
        self.closed = True

    async def make_request(self, bot, method, timeout=None):
        if isinstance(method, GetMe):
            return BOT_USER
        if isinstance(method, GetUpdates):
            if self.conflict:
                self.polling.set()
                raise TelegramConflictError(method=method, message="another poller")
            if self.updates is not None:
                updates, self.updates = self.updates, None
                return updates
            self.polling.set()
            try:
                await asyncio.Future()
            finally:
                self.cancelled = True
        if isinstance(method, SendMessage):
            if self.send_failure is not None:
                raise self.send_failure(method)
            self.sent.append(method)
            return Message.model_validate({
                "message_id": len(self.sent),
                "date": 1796292000,
                "chat": {"id": method.chat_id, "type": "private"},
                "text": method.text,
            })
        raise AssertionError(f"Unexpected Bot API method {type(method).__name__}")

    async def stream_content(self, *args, **kwargs):
        raise AssertionError("This bot does not download files")


def test_routes_private_updates_and_closes_the_polling_session():
    api = StubBotApi([
        incoming(1, "/start"),
        incoming(2, "/help"),
        incoming(3, " 7vk2m-p4qdx "),
        incoming(4, "7VK2M-P4QDX", chat_id=-456, chat_type="group"),
        incoming(5, "/start", chat_id=-456, chat_type="group"),
        incoming(6, "invalid"),
    ])
    with TestClient(create_app(Settings(TEST_TOKEN), api)) as client:
        assert api.polling.wait(3)
        assert client.get("/health/live").status_code == 200
        assert client.get("/health/ready").status_code == 200
        assert [(request.chat_id, request.text) for request in api.sent] == [
            (123, INSTRUCTIONS),
            (123, INSTRUCTIONS),
            (123, BINDING_UNAVAILABLE),
        ]

    assert api.closed
    assert api.cancelled


def test_polling_conflict_keeps_process_alive_but_unready():
    api = StubBotApi([], conflict=True)
    with TestClient(create_app(Settings(TEST_TOKEN), api)) as client:
        assert api.polling.wait(3)
        assert client.get("/health/live").status_code == 200
        assert client.get("/health/ready").status_code == 503

    assert api.closed


def test_normalized_private_codes_reach_java_with_an_independent_limit_per_chat():
    updates = [incoming(i, " 7vk2m-p4qdx ") for i in range(1, 7)]
    updates.extend([
        incoming(7, "7VK2MP4QDX", chat_id=777),
        incoming(8, "7VK2M-P4QDX", chat_id=-456, chat_type="group"),
    ])
    api = StubBotApi(updates)
    calls = []

    async def java(request: httpx.Request) -> httpx.Response:
        assert request.url.path == "/internal/v1/notifications/telegram/confirm"
        credentials = jwt.decode(
            request.headers["Authorization"].removeprefix("Bearer "),
            BOT_TO_JAVA,
            algorithms=["HS256"],
            audience="notification-service",
            issuer="rp-notification-telegram-bot",
            subject="notification-telegram-bot",
        )
        assert credentials["scope"] == ["telegram:confirm"]
        assert credentials["exp"] - credentials["iat"] == 60
        calls.append(json.loads(request.content))
        statuses = {1: 410, 2: 409, 3: 503}
        return httpx.Response(statuses.get(len(calls), 200), json={"status": "CONFIRMED"})

    with TestClient(create_app(INTEGRATED_SETTINGS, api, httpx.MockTransport(java))):
        assert api.polling.wait(3)

    assert calls == ([{"chatId": 123, "code": "7VK2M-P4QDX"}] * 5
                     + [{"chatId": 777, "code": "7VK2M-P4QDX"}])
    assert [message.text for message in api.sent] == [
        "Код недействителен или просрочен. Проверь его или получи новый код в профиле.",
        "Этот Telegram-чат уже привязан к другому аккаунту платформы.",
        BINDING_UNAVAILABLE,
        "Telegram привязан. Настройки уведомлений доступны в профиле.",
        "Telegram привязан. Настройки уведомлений доступны в профиле.",
        "Слишком много попыток. Попробуй снова через минуту.",
        "Telegram привязан. Настройки уведомлений доступны в профиле.",
    ]


def java_headers(scope="telegram:send", audience=("notification-telegram-bot",), key=JAVA_TO_BOT) -> dict:
    now = int(time.time())
    token = jwt.encode({
        "iss": "rp-notification", "sub": "notification-service", "aud": list(audience),
        "iat": now, "exp": now + 60, "scope": [scope],
    }, key, algorithm="HS256")
    return {"Authorization": f"Bearer {token}"}


def test_delivery_authentication_and_errors_are_scoped_to_each_request():
    api = StubBotApi([])
    path = "/internal/v1/telegram/messages"
    payload = {"deliveryId": "824a9e3f-82b5-48be-8f77-720a92836b94", "chatId": 123, "text": "Test message"}
    with TestClient(create_app(INTEGRATED_SETTINGS, api)) as client:
        assert client.post(path, json=payload).status_code == 401
        assert client.post(path, json=payload, headers=java_headers(key=BOT_TO_JAVA)).status_code == 401
        assert client.post(path, json=payload, headers=java_headers(
            audience=("notification-telegram-bot", "identity-service"))).status_code == 401
        assert client.post(path, json=payload, headers=java_headers(scope="telegram:confirm")).status_code == 403
        assert client.post(path, json=payload | {"chatId": -123}, headers=java_headers()).status_code == 422
        assert api.sent == []

        api.send_failure = lambda method: TelegramRetryAfter(method, "Too many requests", retry_after=17)
        limited = client.post(path, json=payload, headers=java_headers())
        assert limited.status_code == 429
        assert limited.headers["Retry-After"] == "17"
        assert limited.json() == {"code": "TELEGRAM_RATE_LIMIT"}

        api.send_failure = lambda method: TelegramNetworkError(method, "Read timeout")
        ambiguous = client.post(path, json=payload, headers=java_headers())
        assert ambiguous.status_code == 502
        assert ambiguous.json() == {"code": "TELEGRAM_SEND_UNKNOWN"}

        api.send_failure = None
        accepted = client.post(path, json=payload, headers=java_headers())
        assert accepted.status_code == 200
        assert accepted.json() == {"providerMessageId": "1"}
        (sent,) = api.sent
        assert (sent.chat_id, sent.text, sent.parse_mode) == (123, "Test message", None)
        assert sent.link_preview_options.is_disabled is True
