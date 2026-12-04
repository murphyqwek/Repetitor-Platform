import logging
import time
from typing import Annotated
from uuid import UUID

import jwt
from aiohttp import ClientConnectorError
from aiogram.exceptions import (
    AiogramError,
    TelegramBadRequest,
    TelegramForbiddenError,
    TelegramNetworkError,
    TelegramNotFound,
    TelegramRetryAfter,
    TelegramUnauthorizedError,
)
from aiogram.types import LinkPreviewOptions
from fastapi import APIRouter, HTTPException, Request
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field, field_validator


router = APIRouter()
logger = logging.getLogger(__name__)


class SendRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")

    delivery_id: UUID = Field(alias="deliveryId")
    chat_id: int = Field(alias="chatId", strict=True, gt=0, le=2**63 - 1)
    text: Annotated[str, Field(strict=True, min_length=1, max_length=4096)]

    @field_validator("text")
    @classmethod
    def reject_blank_text(cls, value: str) -> str:
        if not value.strip():
            raise ValueError("Empty message")
        return value


def _authorize(authorization: str, signing_key: bytes | None) -> None:
    if signing_key is None:
        raise HTTPException(503, detail="TELEGRAM_UNAVAILABLE")
    scheme, _, token = authorization.partition(" ")
    if scheme.lower() != "bearer" or not token:
        raise HTTPException(401, detail="TELEGRAM_UNAUTHENTICATED")
    try:
        claims = jwt.decode(
            token,
            signing_key,
            algorithms=["HS256"],
            issuer="rp-notification",
            subject="notification-service",
            audience="notification-telegram-bot",
            options={"require": ["iss", "sub", "aud", "iat", "exp", "scope"], "verify_iat": False},
        )
        issued, expires = claims["iat"], claims["exp"]
        if (
            claims["aud"] != ["notification-telegram-bot"]
            or type(issued) is not int or type(expires) is not int
            or issued > time.time() + 5 or not issued < expires <= issued + 60
        ):
            raise jwt.InvalidTokenError("Invalid service token claims")
    except (jwt.InvalidTokenError, ValueError, TypeError):
        raise HTTPException(401, detail="TELEGRAM_UNAUTHENTICATED") from None
    scopes = claims["scope"]
    if not isinstance(scopes, list) or not all(isinstance(scope, str) for scope in scopes) or "telegram:send" not in scopes:
        raise HTTPException(403, detail="TELEGRAM_FORBIDDEN")


def _failure(delivery_id: UUID, status: int, code: str, retry_after: int | None = None) -> JSONResponse:
    logger.warning("Telegram delivery %s: %s", delivery_id, code)
    headers = {"Retry-After": str(retry_after)} if retry_after is not None else None
    return JSONResponse({"code": code}, status_code=status, headers=headers)


@router.post("/internal/v1/telegram/messages")
async def send_message(payload: SendRequest, request: Request):
    _authorize(request.headers.get("Authorization", ""), request.app.state.settings.java_to_bot_signing_key)
    try:
        sent = await request.app.state.bot.send_message(
            chat_id=payload.chat_id,
            text=payload.text,
            parse_mode=None,
            link_preview_options=LinkPreviewOptions(is_disabled=True),
        )
    except TelegramRetryAfter as error:
        return _failure(payload.delivery_id, 429, "TELEGRAM_RATE_LIMIT", max(1, error.retry_after))
    except (TelegramForbiddenError, TelegramNotFound):
        return _failure(payload.delivery_id, 422, "TELEGRAM_RECIPIENT_UNAVAILABLE")
    except TelegramBadRequest as error:
        code = ("TELEGRAM_RECIPIENT_UNAVAILABLE" if "chat not found" in error.message.lower()
                else "TELEGRAM_MESSAGE_REJECTED")
        return _failure(payload.delivery_id, 422, code)
    except TelegramUnauthorizedError:
        return _failure(payload.delivery_id, 503, "TELEGRAM_UNAVAILABLE")
    except TelegramNetworkError as error:
        if isinstance(getattr(error, "original", None), ClientConnectorError):
            return _failure(payload.delivery_id, 503, "TELEGRAM_UNAVAILABLE")
        return _failure(payload.delivery_id, 502, "TELEGRAM_SEND_UNKNOWN")
    except (AiogramError, TimeoutError):
        return _failure(payload.delivery_id, 502, "TELEGRAM_SEND_UNKNOWN")
    return {"providerMessageId": str(sent.message_id)}
