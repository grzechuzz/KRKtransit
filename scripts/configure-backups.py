#!/usr/bin/env python3
import argparse
import getpass
import json
import os
from pathlib import Path
import re
import secrets
import stat
import sys


def load_credentials(path):
    metadata = path.stat()
    if metadata.st_uid != os.getuid() or stat.S_IMODE(metadata.st_mode) & 0o077:
        raise ValueError("The credential file must be owned by this user with mode 0600.")
    credentials = json.loads(path.read_text())
    required = {"endpoint", "bucket", "access_key_id", "secret_access_key"}
    if not isinstance(credentials, dict) or set(credentials) != required:
        raise ValueError("Expected endpoint, bucket, access_key_id and secret_access_key.")
    return credentials


def prompt_credentials():
    if not sys.stdin.isatty():
        raise ValueError("Use an interactive terminal or provide --credentials with a protected JSON file.")
    return {
        "endpoint": input("R2 S3 endpoint: ").strip(),
        "bucket": input("Private R2 bucket name: ").strip(),
        "access_key_id": getpass.getpass("Access Key ID: ").strip(),
        "secret_access_key": getpass.getpass("Secret Access Key: ").strip(),
    }


def validate(credentials):
    for value in credentials.values():
        if not isinstance(value, str) or not value or not value.isascii() or any(ord(char) < 33 or ord(char) > 126 for char in value):
            raise ValueError("All credential fields must be nonempty single-line ASCII values without spaces.")
    endpoint = credentials["endpoint"].removeprefix("https://").removesuffix("/")
    if not re.fullmatch(r"[a-f0-9]{32}(?:\.(?:eu|us|fedramp))?\.r2\.cloudflarestorage\.com", endpoint):
        raise ValueError("Use the R2 S3 endpoint without a bucket path.")
    bucket = credentials["bucket"]
    if not re.fullmatch(r"[a-z0-9][a-z0-9-]{1,61}[a-z0-9]", bucket):
        raise ValueError("Use a valid private R2 bucket name.")
    if not re.fullmatch(r"[a-fA-F0-9]{32}", credentials["access_key_id"]):
        raise ValueError("Access Key ID must contain 32 hexadecimal characters.")
    if not re.fullmatch(r"[a-fA-F0-9]{64}", credentials["secret_access_key"]):
        raise ValueError("Secret Access Key must contain 64 hexadecimal characters.")
    credentials["endpoint"] = endpoint


def write_secrets(directory, credentials):
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    metadata = directory.stat()
    if metadata.st_uid != os.getuid() or stat.S_IMODE(metadata.st_mode) & 0o077:
        raise ValueError("The secrets directory must be owned by this user with mode 0700.")
    config = directory / "pgbackrest.conf"
    password_file = directory / "pgbackrest-cipher-pass.txt"
    if config.exists() or password_file.exists():
        raise ValueError("Backup secrets already exist; refusing to replace the repository encryption password.")
    password = secrets.token_hex(32)
    content = "\n".join([
        "[global]",
        f"repo1-s3-endpoint={credentials['endpoint']}",
        f"repo1-s3-bucket={credentials['bucket']}",
        f"repo1-s3-key={credentials['access_key_id']}",
        f"repo1-s3-key-secret={credentials['secret_access_key']}",
        f"repo1-cipher-pass={password}",
        "",
    ])
    created = []
    try:
        for path, value in [(config, content), (password_file, password + "\n")]:
            descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            created.append(path)
            with os.fdopen(descriptor, "w") as stream:
                stream.write(value)
    except OSError:
        for path in created:
            path.unlink()
        raise
    print(f"Created protected configuration: {config}")
    print(f"Save the encryption password from {password_file} in a password manager outside this server.")
    print("No containers, schedules or remote repositories have been changed.")


def main():
    parser = argparse.ArgumentParser(description="Prepare R2 backup credentials and a new repository encryption password without printing secrets.")
    parser.add_argument("--credentials", type=Path, help="Protected JSON file containing endpoint, bucket, access_key_id and secret_access_key.")
    parser.add_argument("--directory", type=Path, default=Path(__file__).resolve().parent.parent,
                        help="Checkout directory; secrets are written to its ignored secrets/ directory.")
    args = parser.parse_args()
    credentials = load_credentials(args.credentials) if args.credentials else prompt_credentials()
    validate(credentials)
    write_secrets(args.directory.resolve() / "secrets", credentials)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as error:
        print(f"Backup configuration failed: {error}", file=sys.stderr)
        sys.exit(1)
