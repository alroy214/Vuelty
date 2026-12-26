import hashlib
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import vuelty_signed_engine_download_diagnostic as diagnostic


class SignedEngineDiagnosticTest(unittest.TestCase):
    def test_fixed_witness_never_emits_unexpected_text_or_suffix(self):
        stage = "phase=BODY_READ category=SOCKET_TIMEOUT evidence=FIRST_BYTES"
        archive = "archive=PACKAGE_PARSE category=REJECTED"
        legacy = "phase=PUBLISH_LINK category=FILESYSTEM evidence=ARCHIVE_VERIFIED"
        slot = "phase=SLOT_ACQUIRE category=FILESYSTEM evidence=DIGEST_VERIFIED"
        move = "phase=PUBLISH_MOVE category=FILESYSTEM evidence=ARCHIVE_VERIFIED"
        final = "phase=CLEANUP category=FILESYSTEM evidence=FINAL_PUBLISHED"
        raw = "\n".join(("unexpected token /private/path", stage, stage, archive, legacy, slot, move, final,
                         stage + " https://example.invalid/private", "archive=UNKNOWN category=IO",
                         "phase=BODY_READ category=UNKNOWN evidence=FIRST_BYTES"))
        self.assertEqual(diagnostic.fixed_lines(raw), (stage, archive, legacy, slot, move, final))

    def test_deadline_observation_is_only_an_explicit_unpublished_opt_in(self):
        with patch("vuelty_signed_standalone_acceptance.report_engine_state"), patch(
                "vuelty_signed_standalone_acceptance.ui.wait", return_value=True) as wait:
            diagnostic.wait_engine_ready()
            diagnostic.wait_engine_ready(unpublished_diagnostic=True)
        self.assertEqual([call.kwargs["timeout"] for call in wait.call_args_list], [360, 630])

    def test_rejects_published_number_and_bad_digest_before_any_tools(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(diagnostic.subprocess, "check_output") as tool:
            directory = Path(temp)
            with self.assertRaises(ValueError):
                diagnostic.validate_candidate(directory, 1215, "a" * 64)
            with self.assertRaises(ValueError):
                diagnostic.validate_candidate(directory, 1216, "bad")
            tool.assert_not_called()

    def test_exact_candidate_rejects_checksum_and_unknown_signer(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            apk = directory / "Vuelty-Preview-v0.3.0-build-1216.apk"
            apk.write_bytes(b"synthetic test bytes, not an APK")
            sha = hashlib.sha256(apk.read_bytes()).hexdigest()
            sums = directory / "SHA256SUMS.txt"
            sums.write_text(f"{'0' * 64}  {apk.name}\n", encoding="ascii")
            with patch.object(diagnostic.subprocess, "check_output") as tool:
                with self.assertRaises(ValueError):
                    diagnostic.validate_candidate(directory, 1216, sha)
                tool.assert_not_called()
            sums.write_text(f"{sha}  {apk.name}\n", encoding="ascii")
            cert = "Verified using v2 scheme (APK Signature Scheme v2): true\n" + "Signer #1 certificate SHA-256 digest: " + "0" * 64 + "\n"
            with patch.object(diagnostic.subprocess, "check_output", return_value=cert):
                with self.assertRaises(ValueError):
                    diagnostic.validate_candidate(directory, 1216, sha)


if __name__ == "__main__":
    unittest.main()
