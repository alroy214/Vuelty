"""Synthetic fail-closed assertions for the signed AI offline proof; no ADB or network."""
import contextlib
import io
import unittest
from unittest.mock import patch

import vuelty_signed_ai_acceptance as ai


class OfflineProofTest(unittest.TestCase):
    def test_default_line_classification_is_exact_and_fail_closed(self):
        cases = {
            "Active default network: none\n": "ABSENT",
            "  Active default network: null\r\n": "ABSENT",
            "Active default network: 100\n": "PRESENT",
            "Active default network: none; unknown\n": "UNKNOWN",
            "Active default network:\nnone\n": "UNKNOWN",
            "Active default network: none\nActive default network: 100\n": "UNKNOWN",
            "Other text: none\n": "UNKNOWN",
        }
        for raw, expected in cases.items():
            with self.subTest(expected=expected, raw=raw):
                self.assertEqual(ai.default_network_state(raw), expected)

    def test_wait_requires_two_consecutive_actual_absent_samples(self):
        states = [("ON", "ABSENT"), ("ON", "PRESENT"), ("ON", "ABSENT"), ("ON", "ABSENT")]
        with patch.object(ai, "offline_state", side_effect=states) as sample, \
             patch.object(ai.time, "monotonic", side_effect=[0, 1, 2, 3, 4]), \
             patch.object(ai.time, "sleep"), contextlib.redirect_stdout(io.StringIO()) as log:
            ai.wait_disconnected()
        self.assertEqual(sample.call_count, 4)
        self.assertIn("airplane=ON default=PRESENT", log.getvalue())
        self.assertNotIn("100", log.getvalue())

    def test_timeout_and_before_after_fail_when_network_unknown_or_present(self):
        with patch.object(ai, "offline_state", return_value=("ON", "UNKNOWN")), \
             patch.object(ai.time, "monotonic", side_effect=[0, 1, 61]), \
             patch.object(ai.time, "sleep"), contextlib.redirect_stdout(io.StringIO()) as log:
            with self.assertRaises(ValueError):
                ai.wait_disconnected()
        self.assertEqual(log.getvalue().strip(), "Offline proof settling: airplane=ON default=UNKNOWN")
        for state in [("ON", "PRESENT"), ("ON", "UNKNOWN"), ("OFF", "ABSENT"), ("UNKNOWN", "ABSENT")]:
            with patch.object(ai, "offline_state", return_value=state), contextlib.redirect_stdout(io.StringIO()):
                with self.assertRaises(ValueError):
                    ai.assert_disconnected("before-send")
                with self.assertRaises(ValueError):
                    ai.assert_disconnected("after-answer")
        with patch.object(ai, "offline_state", return_value=("ON", "ABSENT")), contextlib.redirect_stdout(io.StringIO()):
            ai.assert_disconnected("before-send")
            ai.assert_disconnected("after-answer")


if __name__ == "__main__":
    unittest.main()
