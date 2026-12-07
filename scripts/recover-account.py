import argparse
import base64
import getpass
import hashlib
import secrets
import subprocess
import sys
import time
import uuid
import warnings


BACKEND = "personal-device-lab-backend-1"
DATABASE = "personal-device-lab-database-1"


def password_hash(password, salt=None):
    if not 12 <= len(password) <= 128 or any(not 32 <= ord(character) <= 126 for character in password):
        raise ValueError("Use 12 to 128 printable ASCII characters for this recovery password.")
    salt = secrets.token_bytes(16) if salt is None else salt
    if len(salt) != 16:
        raise ValueError("Recovery salt must contain 16 bytes.")
    key = hashlib.pbkdf2_hmac("sha256", password.encode("utf-8"), salt, 600_000, dklen=32)
    return "600000:{}:{}".format(base64.b64encode(salt).decode("ascii"), base64.b64encode(key).decode("ascii"))


def reset_sql(installation_id, encoded):
    installation_id = str(uuid.UUID(installation_id))
    parts = encoded.split(":")
    if len(parts) != 3 or parts[0] != "600000":
        raise ValueError("Invalid password encoding.")
    salt = base64.b64decode(parts[1], validate=True)
    key = base64.b64decode(parts[2], validate=True)
    if len(salt) != 16 or len(key) != 32 or any("'" in part for part in parts):
        raise ValueError("Invalid password encoding.")
    event_id = str(uuid.uuid4())
    timestamp = int(time.time() * 1000)
    return f"""BEGIN;
SET LOCAL lock_timeout = '5s';
SET LOCAL statement_timeout = '15s';
DO $recovery$
DECLARE owner_id VARCHAR(36);
BEGIN
    SELECT user_id INTO STRICT owner_id FROM devices WHERE installation_id = '{installation_id}';
    PERFORM id FROM users WHERE id = owner_id FOR UPDATE;
    UPDATE users SET password_hash = '{encoded}' WHERE id = owner_id;
    DELETE FROM sessions WHERE user_id = owner_id;
    DELETE FROM pairings WHERE user_id = owner_id;
    INSERT INTO audit_events (id, user_id, event_type, created_at)
        VALUES ('{event_id}', owner_id, 'password_reset', {timestamp});
END $recovery$;
COMMIT;
"""


def run_command(arguments, input_text=None):
    if arguments and arguments[0] == "sudo":
        arguments = ["sudo", "-n", *arguments[1:]]
    try:
        result = subprocess.run(arguments, input=input_text, text=True, capture_output=True, timeout=60)
    except (OSError, subprocess.TimeoutExpired) as failure:
        raise RuntimeError("VM command could not complete; inspect container health before retrying.") from failure
    if result.returncode != 0:
        raise RuntimeError("VM command failed; database errors roll back the recovery transaction. No credentials are displayed.")
    return result.stdout.strip()


def recover(installation_id, encoded, runner=run_command):
    sql = reset_sql(installation_id, encoded)
    state = runner(["sudo", "docker", "inspect", BACKEND, "--format", "{{.State.Running}}"])
    if state != "true":
        raise RuntimeError("Backend is not running; stop and resolve its health before recovery.")
    try:
        runner(["sudo", "docker", "stop", BACKEND])
        runner(["sudo", "docker", "exec", "-i", DATABASE, "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1", "-U", "personal", "-d", "personal"], sql)
    finally:
        try:
            runner(["sudo", "docker", "start", BACKEND])
        except RuntimeError as failure:
            raise RuntimeError("Backend restart failed. Recovery may have committed; check VM health and start only the backend before trying to sign in.") from failure


def main():
    parser = argparse.ArgumentParser(description="Owner-only recovery of the account linked to an existing installation.")
    parser.add_argument("--installation-id", required=True, type=uuid.UUID)
    args = parser.parse_args()
    if sys.platform != "linux":
        parser.exit(1, "Run this helper only on the owner-controlled Linux VM, not the restricted local PC.\n")
    print("This resets the account linked to this installation, removes its sessions/pairings, and retains its devices.")
    print("Only the backend is briefly stopped. Do not share the password or this terminal while entering it.")
    if input("Type RESET to continue: ") != "RESET":
        print("Cancelled; no changes made.")
        return
    try:
        with warnings.catch_warnings():
            warnings.simplefilter("error", getpass.GetPassWarning)
            password = getpass.getpass("New password (12-128 printable ASCII characters): ")
            confirmation = getpass.getpass("Confirm new password: ")
        if password != confirmation:
            raise ValueError("Passwords do not match; no changes made.")
        encoded = password_hash(password)
        del password, confirmation
        recover(str(args.installation_id), encoded)
    except (ValueError, RuntimeError, getpass.GetPassWarning, EOFError) as failure:
        parser.exit(1, f"Recovery stopped: {failure}\n")
    print("Password reset committed and backend start completed. Sign in with the original email and new password.")
    print("Existing device records were retained. Check /ready and Telethon operation separately.")


if __name__ == "__main__":
    main()