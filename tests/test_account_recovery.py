import base64
import hashlib
import os
import re
import runpy
import subprocess
import unittest
import uuid
from pathlib import Path
from unittest.mock import patch


helper = runpy.run_path(str(Path(__file__).resolve().parents[1] / "scripts" / "recover-account.py"))
password_hash = helper["password_hash"]
reset_sql = helper["reset_sql"]
recover = helper["recover"]


class AccountRecoveryTest(unittest.TestCase):
    def setUp(self):
        self.installation = str(uuid.uuid4())
        self.encoded = password_hash("recovery test passphrase", bytes(range(16)))

    def test_hash_matches_backend_format(self):
        iterations, salt, key = self.encoded.split(":")
        self.assertEqual("600000", iterations)
        self.assertEqual(bytes(range(16)), base64.b64decode(salt))
        expected = hashlib.pbkdf2_hmac("sha256", b"recovery test passphrase", bytes(range(16)), 600_000, dklen=32)
        self.assertEqual(expected, base64.b64decode(key))
        self.assertNotIn("recovery test passphrase", self.encoded)

    def test_invalid_passwords_and_salts_rejected(self):
        for password in ("short", "x" * 129, "x" * 12 + "\n", "x" * 12 + "\u00e9"):
            with self.subTest(password_length=len(password)), self.assertRaises(ValueError):
                password_hash(password)
        with self.assertRaises(ValueError):
            password_hash("recovery test passphrase", b"short")

    def test_sql_is_scoped_transaction_and_preserves_devices(self):
        sql = reset_sql(self.installation, self.encoded)
        self.assertTrue(sql.startswith("BEGIN;"))
        self.assertTrue(sql.endswith("COMMIT;\n"))
        self.assertIn("INTO STRICT owner_id", sql)
        self.assertIn(f"installation_id = '{self.installation}'", sql)
        self.assertIn("UPDATE users SET password_hash", sql)
        self.assertIn("DELETE FROM sessions WHERE user_id = owner_id", sql)
        self.assertIn("DELETE FROM pairings WHERE user_id = owner_id", sql)
        self.assertIn("'password_reset'", sql)
        self.assertNotIn("DELETE FROM devices", sql)
        self.assertNotIn("DELETE FROM users", sql)

    def test_untrusted_sql_inputs_rejected_before_commands(self):
        for installation, encoded in (("x'; DELETE FROM users; --", self.encoded), (self.installation, "600000:x':bad")):
            with self.subTest(installation=installation), self.assertRaises(ValueError):
                recover(installation, encoded, lambda *args: self.fail("A command ran for invalid input"))

    def test_only_backend_is_stopped_and_restarted(self):
        calls = []

        def runner(arguments, input_text=None):
            calls.append((arguments, input_text))
            return "true" if "inspect" in arguments else ""

        recover(self.installation, self.encoded, runner)
        self.assertEqual(["inspect", "stop", "exec", "start"], [arguments[2] for arguments, _ in calls])
        self.assertEqual(helper["BACKEND"], calls[1][0][-1])
        self.assertEqual(helper["BACKEND"], calls[3][0][-1])
        self.assertIn("ON_ERROR_STOP=1", calls[2][0])
        self.assertIsNotNone(calls[2][1])
        self.assertTrue(all(self.encoded not in " ".join(arguments) for arguments, _ in calls))

    def test_sql_failure_restarts_backend_and_propagates(self):
        calls = []

        def runner(arguments, input_text=None):
            calls.append(arguments)
            if "exec" in arguments:
                raise RuntimeError("Synthetic database failure")
            return "true" if "inspect" in arguments else ""

        with self.assertRaisesRegex(RuntimeError, "Synthetic database failure"):
            recover(self.installation, self.encoded, runner)
        self.assertEqual("start", calls[-1][2])

    def test_stop_failure_still_attempts_backend_start(self):
        calls = []

        def runner(arguments, input_text=None):
            calls.append(arguments)
            if "stop" in arguments:
                raise RuntimeError("Synthetic stop failure")
            return "true" if "inspect" in arguments else ""

        with self.assertRaisesRegex(RuntimeError, "Synthetic stop failure"):
            recover(self.installation, self.encoded, runner)
        self.assertEqual("start", calls[-1][2])
        self.assertFalse(any("exec" in arguments for arguments in calls))

    def test_unhealthy_backend_is_not_started_or_changed(self):
        calls = []

        def runner(arguments, input_text=None):
            calls.append(arguments)
            return "false"

        with self.assertRaisesRegex(RuntimeError, "not running"):
            recover(self.installation, self.encoded, runner)
        self.assertEqual(1, len(calls))

    def test_real_command_uses_noninteractive_sudo_and_stdin(self):
        with patch.object(subprocess, "run", return_value=subprocess.CompletedProcess([], 0, stdout="true\n", stderr="")) as command:
            self.assertEqual("true", helper["run_command"](["sudo", "docker", "inspect"], "synthetic SQL"))
        self.assertEqual(["sudo", "-n", "docker", "inspect"], command.call_args.args[0])
        self.assertEqual("synthetic SQL", command.call_args.kwargs["input"])


@unittest.skipUnless(os.getenv("RECOVERY_TEST_DISPOSABLE") == "ci-disposable-only", "Requires the isolated recovery-checks CI PostgreSQL service")
class PostgresAccountRecoveryTest(unittest.TestCase):
    def sql(self, text, success=True):
        container = os.environ["RECOVERY_TEST_CONTAINER"]
        self.assertIsNotNone(re.fullmatch(r"[0-9a-f]{64}", container))
        command = ["docker", "exec", "-i", container, "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1", "-U", "personal_test", "-d", "personal_test"]
        result = subprocess.run(command, input=text, text=True, capture_output=True, timeout=30)
        if success:
            self.assertEqual(0, result.returncode, result.stderr)
        else:
            self.assertNotEqual(0, result.returncode)

    def test_postgres_atomic_reset_scoping_and_missing_installation(self):
        owner, other, installation, device, session, other_session, event = [str(uuid.uuid4()) for _ in range(7)]
        access, refresh, other_access, other_refresh, pairing = [uuid.uuid4().hex * 2 for _ in range(5)]
        schema = (Path(__file__).resolve().parents[1] / "backend" / "src" / "main" / "resources" / "db" / "V001__identity.sql").read_text(encoding="utf-8")
        self.sql(schema)
        try:
            self.sql(f"""BEGIN;
INSERT INTO users VALUES ('{owner}', '{owner}@example.com', 'prior-hash', 1), ('{other}', '{other}@example.com', 'other-hash', 1);
INSERT INTO devices VALUES ('{device}', '{owner}', '{installation}', 'Recovery fixture', 'Test', 'Test', '13', NULL, 'offline', 1, NULL);
INSERT INTO sessions VALUES ('{session}', '{owner}', '{device}', '{access}', '{refresh}', 2, 9223372036854775807), ('{other_session}', '{other}', NULL, '{other_access}', '{other_refresh}', 2, 9223372036854775807);
INSERT INTO pairings VALUES ('{pairing}', '{owner}', '{installation}', 9223372036854775807, NULL);
INSERT INTO audit_events VALUES ('{event}', '{owner}', 'account_created', 1);
COMMIT;
""")
            encoded = password_hash("recovery test passphrase", bytes(range(16)))
            self.sql(reset_sql(str(uuid.uuid4()), encoded), success=False)
            self.sql(f"""DO $check$ BEGIN
IF (SELECT password_hash FROM users WHERE id = '{owner}') <> 'prior-hash'
OR (SELECT COUNT(*) FROM sessions WHERE user_id = '{owner}') <> 1
THEN RAISE EXCEPTION 'Failed reset changed credentials or sessions'; END IF;
END $check$;
""")
            self.sql(reset_sql(installation, encoded))
            self.sql(f"""DO $check$ BEGIN
IF (SELECT password_hash FROM users WHERE id = '{owner}') <> '{encoded}'
OR (SELECT password_hash FROM users WHERE id = '{other}') <> 'other-hash'
OR (SELECT COUNT(*) FROM sessions WHERE user_id = '{owner}') <> 0
OR (SELECT COUNT(*) FROM sessions WHERE user_id = '{other}') <> 1
OR (SELECT COUNT(*) FROM pairings WHERE user_id = '{owner}') <> 0
OR (SELECT COUNT(*) FROM devices WHERE id = '{device}' AND user_id = '{owner}') <> 1
OR (SELECT COUNT(*) FROM audit_events WHERE user_id = '{owner}' AND event_type = 'password_reset') <> 1
THEN RAISE EXCEPTION 'Recovery violated account scoping or device preservation'; END IF;
END $check$;
""")
        finally:
            self.sql(f"DELETE FROM users WHERE id IN ('{owner}', '{other}');")


if __name__ == "__main__":
    unittest.main()