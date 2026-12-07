import base64
import os
import unittest
from unittest.mock import patch

from app.settings import Settings


class SettingsTest(unittest.TestCase):
    def test_reads_token_without_exposing_it_in_repr(self):
        dummy = "123456789:dummy_bot_token"
        with patch.dict(os.environ, {"TELEGRAM_BOT_TOKEN": f" {dummy} "}, clear=True):
            settings = Settings.from_environment()
        self.assertEqual(settings.telegram_bot_token, dummy)
        self.assertNotIn(dummy, repr(settings))

    def test_missing_and_invalid_tokens_are_rejected(self):
        for variables in ({}, {"TELEGRAM_BOT_TOKEN": "invalid value"}):
            with self.subTest(variables=variables), patch.dict(os.environ, variables, clear=True):
                with self.assertRaisesRegex(ValueError, "TELEGRAM_BOT_TOKEN") as error:
                    Settings.from_environment()
                self.assertNotIn("invalid value", str(error.exception))

    def test_internal_keys_must_be_a_separate_pair(self):
        token = "123456789:dummy_bot_token"
        with self.assertRaisesRegex(ValueError, "different values"):
            Settings(token, bot_to_java_signing_key=b"x" * 32, java_to_bot_signing_key=b"x" * 32)
        with self.assertRaisesRegex(ValueError, "different values"):
            Settings(token, bot_to_java_signing_key=b"x" * 32)
        with patch.dict(os.environ, {
            "TELEGRAM_BOT_TOKEN": token,
            "NOTIFICATION_SERVICE_URL": "http://notification:8080",
            "NOTIFICATION_BOT_TO_JAVA_SIGNING_KEY": base64.b64encode(b"b" * 32).decode(),
            "NOTIFICATION_JAVA_TO_BOT_SIGNING_KEY": base64.b64encode(b"j" * 32).decode(),
        }, clear=True):
            config = Settings.from_environment()
        self.assertEqual(config.bot_to_java_signing_key, b"b" * 32)
        self.assertEqual(config.java_to_bot_signing_key, b"j" * 32)
        self.assertNotIn("b" * 32, repr(config))
