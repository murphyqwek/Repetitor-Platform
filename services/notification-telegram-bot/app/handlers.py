import re
import time
from collections import OrderedDict

from aiogram import F, Router
from aiogram.enums import ChatType
from aiogram.filters import Command
from aiogram.types import Message

from .notification_client import Confirmation, NotificationClient


INSTRUCTIONS = (
    "Открой профиль на платформе «Репетитор» и выбери «Уведомления» → "
    "«Telegram» → «Получить код». Отправь код сюда в течение двух часов."
)
BINDING_UNAVAILABLE = (
    "Подтверждение Telegram пока недоступно. "
    "Попробуй снова позже. Если срок кода истёк, получи новый код в профиле."
)
_REPLIES = {
    Confirmation.CONFIRMED: "Telegram привязан. Настройки уведомлений доступны в профиле.",
    Confirmation.INVALID_CODE: "Код недействителен или просрочен. Проверь его или получи новый код в профиле.",
    Confirmation.CHAT_ALREADY_USED: "Этот Telegram-чат уже привязан к другому аккаунту платформы.",
    Confirmation.RATE_LIMITED: "Слишком много попыток. Попробуй снова через минуту.",
    Confirmation.UNAVAILABLE: BINDING_UNAVAILABLE,
}
_CODE = re.compile(
    r"[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{5}-?[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{5}",
    re.IGNORECASE | re.ASCII,
)


def binding_code(text: str | None) -> str | None:
    if text is None or not _CODE.fullmatch(value := text.strip()):
        return None
    canonical = value.replace("-", "").upper()
    return f"{canonical[:5]}-{canonical[5:]}"


class ConfirmationLimit:
    def __init__(self):
        self._windows: OrderedDict[int, tuple[float, int]] = OrderedDict()

    def take(self, chat_id: int) -> bool:
        now = time.monotonic()
        while self._windows and next(iter(self._windows.values()))[0] <= now:
            self._windows.popitem(last=False)

        window = self._windows.get(chat_id)
        if window is None:
            if len(self._windows) >= 10_000:
                return False
            self._windows[chat_id] = (now + 60, 1)
            return True
        expires, attempts = window
        if attempts >= 5:
            return False
        self._windows[chat_id] = (expires, attempts + 1)
        return True


async def show_instructions(message: Message) -> None:
    await message.answer(INSTRUCTIONS)


def create_router(notifications: NotificationClient) -> Router:
    limit = ConfirmationLimit()

    async def receive_code(message: Message) -> None:
        code = binding_code(message.text)
        chat_id = message.chat.id
        if code is None or chat_id <= 0:
            return
        if not limit.take(chat_id):
            await message.answer(_REPLIES[Confirmation.RATE_LIMITED])
            return
        result = await notifications.confirm(code, chat_id)
        await message.answer(_REPLIES[result])

    router = Router()
    router.message.filter(F.chat.type == ChatType.PRIVATE)
    router.message.register(show_instructions, Command("start", "help"))
    router.message.register(receive_code, F.text)
    return router
