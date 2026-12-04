import asyncio
import logging
from contextlib import asynccontextmanager, suppress

import httpx
from aiogram import Bot, Dispatcher
from aiogram.client.session.aiohttp import AiohttpSession
from aiogram.client.session.base import BaseSession
from aiogram.exceptions import TelegramNetworkError, TelegramRetryAfter, TelegramServerError
from aiogram.methods import GetUpdates
from fastapi import FastAPI, HTTPException, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse

from .handlers import create_router
from .messaging import router as messaging_router
from .notification_client import NotificationClient
from .settings import Settings


logger = logging.getLogger(__name__)


async def run_polling(application: FastAPI, dispatcher: Dispatcher, bot: Bot) -> None:
    delay = 1
    try:
        while True:
            try:
                await dispatcher.start_polling(
                    bot,
                    polling_timeout=10,
                    allowed_updates=dispatcher.resolve_used_update_types(),
                    handle_as_tasks=False,
                    handle_signals=False,
                    close_bot_session=False,
                )
                return
            except (TelegramNetworkError, TelegramServerError, TelegramRetryAfter) as error:
                application.state.polling_ready = False
                logger.warning("Telegram polling startup failed (%s), retrying", type(error).__name__)
                retry_after = error.retry_after if isinstance(error, TelegramRetryAfter) else 0
                await asyncio.sleep(max(delay, retry_after))
                delay = min(delay * 2, 15)
            except Exception as error:
                logger.error("Telegram polling stopped (%s)", type(error).__name__)
                return
    finally:
        application.state.polling_ready = False


def create_app(
    settings: Settings | None = None,
    session: BaseSession | None = None,
    notification_transport: httpx.AsyncBaseTransport | None = None,
) -> FastAPI:
    @asynccontextmanager
    async def lifespan(application: FastAPI):
        config = settings if settings is not None else Settings.from_environment()
        bot_session = session if session is not None else AiohttpSession(timeout=10)

        async def observe_polling(make_request, bot, method):
            polling_request = isinstance(method, GetUpdates)
            try:
                result = await make_request(bot, method)
            except Exception:
                if polling_request:
                    application.state.polling_ready = False
                raise
            if polling_request:
                application.state.polling_ready = True
            return result

        bot_session.middleware.register(observe_polling)
        application.state.polling_ready = False
        try:
            async with httpx.AsyncClient(
                base_url=config.notification_service_url,
                timeout=httpx.Timeout(4, connect=2),
                transport=notification_transport,
                trust_env=False,
            ) as http:
                bot = Bot(token=config.telegram_bot_token, session=bot_session)
                application.state.bot = bot
                application.state.settings = config
                dispatcher = Dispatcher()
                dispatcher.include_router(create_router(NotificationClient(http, config.bot_to_java_signing_key)))
                polling = asyncio.create_task(run_polling(application, dispatcher, bot))
                try:
                    yield
                finally:
                    if not polling.done():
                        try:
                            await dispatcher.stop_polling()
                        except RuntimeError:
                            polling.cancel()
                    with suppress(asyncio.CancelledError):
                        await polling
        finally:
            await bot_session.close()

    application = FastAPI(lifespan=lifespan, docs_url=None, redoc_url=None, openapi_url=None)
    application.state.polling_ready = False
    application.include_router(messaging_router)

    @application.exception_handler(HTTPException)
    async def http_error(_request, error: HTTPException) -> JSONResponse:
        headers = {"WWW-Authenticate": "Bearer"} if error.status_code == 401 else None
        return JSONResponse({"code": error.detail}, status_code=error.status_code, headers=headers)

    @application.exception_handler(RequestValidationError)
    async def invalid_delivery(_request, _error) -> JSONResponse:
        return JSONResponse({"code": "TELEGRAM_MESSAGE_REJECTED"}, status_code=422)

    @application.get("/health/live")
    async def live() -> dict[str, str]:
        return {"status": "ok"}

    @application.get("/health/ready")
    async def ready(response: Response) -> dict[str, str]:
        if not application.state.polling_ready:
            response.status_code = 503
            return {"status": "unavailable"}
        return {"status": "ok"}

    return application


app = create_app()
