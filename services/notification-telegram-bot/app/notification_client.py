import time
from enum import StrEnum

import httpx
import jwt


class Confirmation(StrEnum):
    CONFIRMED = "CONFIRMED"
    INVALID_CODE = "INVALID_CODE"
    CHAT_ALREADY_USED = "CHAT_ALREADY_USED"
    RATE_LIMITED = "RATE_LIMITED"
    UNAVAILABLE = "UNAVAILABLE"


class NotificationClient:
    def __init__(self, http: httpx.AsyncClient, signing_key: bytes | None):
        self._http = http
        self._signing_key = signing_key

    async def confirm(self, code: str, chat_id: int) -> Confirmation:
        if self._signing_key is None:
            return Confirmation.UNAVAILABLE
        now = int(time.time())
        token = jwt.encode({
            "iss": "rp-notification-telegram-bot",
            "sub": "notification-telegram-bot",
            "aud": ["notification-service"],
            "iat": now,
            "exp": now + 60,
            "scope": ["telegram:confirm"],
        }, self._signing_key, algorithm="HS256")
        try:
            response = await self._http.post(
                "/internal/v1/notifications/telegram/confirm",
                headers={"Authorization": f"Bearer {token}"},
                json={"code": code, "chatId": chat_id},
            )
        except httpx.RequestError:
            return Confirmation.UNAVAILABLE

        match response.status_code:
            case 200:
                try:
                    result = response.json()
                except ValueError:
                    return Confirmation.UNAVAILABLE
                if isinstance(result, dict) and result.get("status") == "CONFIRMED":
                    return Confirmation.CONFIRMED
            case 410:
                return Confirmation.INVALID_CODE
            case 409:
                return Confirmation.CHAT_ALREADY_USED
            case 429:
                return Confirmation.RATE_LIMITED
        return Confirmation.UNAVAILABLE
