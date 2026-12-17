#!/usr/bin/env python3
import argparse
from datetime import datetime, timezone
import fcntl
import json
import os
from pathlib import Path
import subprocess
import sys
import time


ARCHIVE_STATUS_SQL = """
SELECT json_build_object(
    'archive_mode', current_setting('archive_mode'),
    'failed_after_success', coalesce(last_failed_time > coalesce(last_archived_time, 'epoch'::timestamptz), false),
    'ready_count', (SELECT count(*) FROM pg_ls_archive_statusdir() WHERE name LIKE '%.ready'),
    'oldest_ready_seconds', (SELECT coalesce(max(extract(epoch FROM clock_timestamp() - modification)), 0)
                             FROM pg_ls_archive_statusdir() WHERE name LIKE '%.ready')
) FROM pg_stat_archiver;
"""


def compose_command(args):
    directory = args.directory.resolve()
    command = ["docker", "compose", "--project-directory", str(directory), "--project-name", args.project,
               "--env-file", str(directory / ".env")]
    for path in args.env_file:
        command.extend(["--env-file", str(directory / path)])
    for path in ["compose.yaml", "compose.backup.yaml", *args.compose_file]:
        command.extend(["--file", str(directory / path)])
    return command


def execute(command):
    result = subprocess.run(command, text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    if result.returncode:
        if result.stdout:
            print(result.stdout, file=sys.stderr, end="")
        if result.stderr:
            print(result.stderr, file=sys.stderr, end="")
        raise RuntimeError(f"Command failed with exit status {result.returncode}.")
    if result.stderr:
        print(result.stderr, file=sys.stderr, end="")
    return result.stdout


def in_postgres(compose, *command):
    return execute([*compose, "exec", "--no-TTY", "--user", "postgres", "postgres", *command])


def validate_target(compose, args):
    containers = execute([*compose, "ps", "--quiet", "postgres"]).split()
    if len(containers) != 1:
        raise RuntimeError("Expected exactly one running PostgreSQL container.")
    labels = json.loads(execute(["docker", "inspect", "--format", "{{json .Config.Labels}}", containers[0]]))
    directory = labels.get("com.docker.compose.project.working_dir", "")
    if (labels.get("com.docker.compose.project") != args.project
            or labels.get("com.docker.compose.service") != "postgres"
            or not directory or Path(directory).resolve() != args.directory.resolve()):
        raise RuntimeError("PostgreSQL belongs to another Compose checkout; refusing to run backup operations.")


def pgbackrest(compose, *arguments):
    return in_postgres(compose, "pgbackrest", "--stanza=krktransit", *arguments)


def check_local(compose, args):
    disk = in_postgres(compose, "df", "-Pk", "/var/lib/postgresql/data")
    free_bytes = int(disk.splitlines()[-1].split()[3]) * 1024
    if free_bytes < args.minimum_free_gib * 1024 ** 3:
        raise RuntimeError(f"Database filesystem has only {free_bytes / 1024 ** 3:.2f} GiB free.")
    state = json.loads(in_postgres(compose, "psql", "--no-psqlrc", "--username", "krktransit_admin",
                                   "--dbname", "krktransit", "--set", "ON_ERROR_STOP=1", "--tuples-only",
                                   "--no-align", "--command", ARCHIVE_STATUS_SQL))
    if state["archive_mode"] != "on":
        raise RuntimeError("PostgreSQL WAL archiving is not enabled.")
    if state["failed_after_success"]:
        raise RuntimeError("WAL archiving failed after its latest success.")
    if float(state["oldest_ready_seconds"]) > args.maximum_archive_delay_seconds:
        raise RuntimeError(f"WAL archive backlog is {float(state['oldest_ready_seconds']):.0f} seconds old ({state['ready_count']} segments).")
    return free_bytes, state


def read_repository(compose):
    repositories = json.loads(pgbackrest(compose, "--output=json", "info"))
    if len(repositories) != 1 or repositories[0].get("name") != "krktransit":
        raise RuntimeError("Expected exactly the krktransit backup stanza.")
    return repositories[0]


def check_repository(compose, args):
    stanza = read_repository(compose)
    if stanza.get("status", {}).get("code") != 0:
        raise RuntimeError("The backup repository is not healthy or has no completed backup.")
    backups = stanza.get("backup", [])
    if not backups:
        raise RuntimeError("No completed production backup exists.")
    latest = max(backups, key=lambda backup: backup["timestamp"]["stop"])
    age_hours = (time.time() - latest["timestamp"]["stop"]) / 3600
    if age_hours > args.maximum_backup_age_hours:
        raise RuntimeError(f"Latest successful backup is {age_hours:.1f} hours old.")
    if age_hours < -0.1:
        raise RuntimeError("Backup timestamps are in the future; check system clocks.")
    return latest, age_hours


def scheduled_type(compose):
    stanza = read_repository(compose)
    full_backups = [backup for backup in stanza.get("backup", []) if backup["type"] == "full"]
    if not full_backups:
        return "full"
    latest = max(backup["timestamp"]["stop"] for backup in full_backups)
    now = datetime.now(timezone.utc)
    latest_date = datetime.fromtimestamp(latest, timezone.utc).date()
    if latest_date == now.date():
        return "incr"
    if now.weekday() == 6 or now.timestamp() - latest >= 7 * 86400:
        return "full"
    return "incr"


def run_operation(compose, args):
    operation = args.operation
    if operation == "info":
        print(pgbackrest(compose, "info"), end="")
        return
    if operation == "init":
        print(pgbackrest(compose, "stanza-create"), end="")
        print(pgbackrest(compose, "check"), end="")
        check_local(compose, args)
        print("Stanza and WAL archive verified.")
        return
    check_local(compose, args)
    if operation == "scheduled":
        operation = scheduled_type(compose)
    if operation in {"full", "incr"}:
        print(f"Starting {operation} backup.", flush=True)
        print(pgbackrest(compose, f"--type={operation}", "--log-level-console=info", "backup"), end="", flush=True)
    free_bytes, state = check_local(compose, args)
    latest, age_hours = check_repository(compose, args)
    print(f"OK: latest backup {latest['label']}, age {age_hours:.1f} hours; "
          f"{free_bytes / 1024 ** 3:.2f} GiB free; {state['ready_count']} WAL segments awaiting archive.")


def positive_number(value):
    result = float(value)
    if not 0 < result < float("inf"):
        raise argparse.ArgumentTypeError("Value must be positive and finite.")
    return result


def main():
    parser = argparse.ArgumentParser(description="Run pgBackRest operations inside the existing PostgreSQL service; never starts or recreates containers.")
    parser.add_argument("operation", choices=["init", "full", "incr", "scheduled", "check", "info"])
    parser.add_argument("--directory", type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument("--project", default="krktransit")
    parser.add_argument("--compose-file", action="append", default=[], help="Additional Compose override relative to the checkout; repeat as needed.")
    parser.add_argument("--env-file", action="append", default=[], help="Additional environment file relative to the checkout; repeat as needed.")
    parser.add_argument("--minimum-free-gib", type=positive_number, default=8)
    parser.add_argument("--maximum-backup-age-hours", type=positive_number, default=30)
    parser.add_argument("--maximum-archive-delay-seconds", type=positive_number, default=600)
    args = parser.parse_args()
    compose = compose_command(args)
    validate_target(compose, args)
    if args.operation in {"check", "info"}:
        run_operation(compose, args)
        return
    os.umask(0o077)
    logs = args.directory.resolve() / "logs" / "backups"
    logs.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (logs / "operation.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise RuntimeError("Another backup operation is running.")
        run_operation(compose, args)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, RuntimeError) as error:
        print(f"Backup operation failed: {error}", file=sys.stderr)
        sys.exit(1)
