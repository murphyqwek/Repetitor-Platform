import base64
import binascii
import os
import re
from dataclasses import dataclass, field
from urllib.parse import urlsplit


_TOKEN_PATTERN = re.compile(r"[1-9][0-9]*:[A-Za-z0-9_-]+")


@dataclass(frozen=True, slots=True)
class Settings:
    telegram_bot_token: str = field(repr=False)
    notification_service_url: str = "http://localhost:8080"
    bot_to_java_signing_key: bytes | None = field(default=None, repr=False)
    java_to_bot_signing_key: bytes | None = field(default=None, repr=False)

    def __post_init__(self) -> None:
        if not _TOKEN_PATTERN.fullmatch(self.telegram_bot_token):
            raise ValueError("TELEGRAM_BOT_TOKEN must contain a valid Telegram bot token")
        try:
            url = urlsplit(self.notification_service_url)
            valid_url = (
                url.scheme in {"http", "https"} and url.hostname and url.username is None
                and url.path in {"", "/"} and not url.query and not url.fragment
                and (url.port is None or url.port > 0)
            )
        except ValueError:
            valid_url = False
        if not valid_url:
            raise ValueError("NOTIFICATION_SERVICE_URL must be an HTTP(S) origin")
        keys = (self.bot_to_java_signing_key, self.java_to_bot_signing_key)
        if any(key is not None and len(key) != 32 for key in keys):
            raise ValueError("Notification signing keys must contain 32 bytes")
        if (keys[0] is None) != (keys[1] is None) or keys[0] is not None and keys[0] == keys[1]:
            raise ValueError("Configure both notification signing keys with different values")

    @classmethod
    def from_environment(cls) -> "Settings":
        return cls(
            telegram_bot_token=os.getenv("TELEGRAM_BOT_TOKEN", "").strip(),
            notification_service_url=os.getenv("NOTIFICATION_SERVICE_URL", "http://localhost:8080").strip(),
            bot_to_java_signing_key=_signing_key("NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY"),
            java_to_bot_signing_key=_signing_key("NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY"),
        )


def _signing_key(name: str) -> bytes | None:
    value = os.getenv(name, "").strip()
    if not value:
        return None
    try:
        key = base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError):
        raise ValueError(f"{name} must be a Base64-encoded 32-byte key") from None
    if len(key) != 32:
        raise ValueError(f"{name} must be a Base64-encoded 32-byte key")
    return key
