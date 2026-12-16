#!/usr/bin/env python3
"""Privately provision exactly four accounts in a new, empty preview database.

Runs the reviewed Song Social jar on loopback only; never provisions a hosted web
service or sends invitations. On failure stop and inspect/recreate the disposable
database before retrying. Never run this with production database credentials.
"""

from __future__ import annotations

import argparse
from contextlib import contextmanager
from getpass import GetPassWarning, getpass
from http.cookiejar import CookieJar
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.error import URLError
from urllib.request import HTTPCookieProcessor, HTTPRedirectHandler, ProxyHandler, build_opener
import uuid
import warnings

from smoke_http import Client

ROOT = Path(__file__).resolve().parent.parent
JAR = ROOT / "apps/api/target/song-social-api-0.1.0.jar"
LOOPBACK = "127.0.0.1"
# Prevent accidentally aiming these registration credentials at a production DB.
DB_NAME = re.compile(r"song_social_preview(?:_[a-z0-9]+)?")
RENDER_HOST = re.compile(r"dpg-[a-z0-9-]+(?:\.[a-z0-9-]+)*\.render\.com")
EMAIL = re.compile(r"[^\s@]+@[^\s@]+\.[^\s@]+")


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


class BootstrapClient(Client):
    def __init__(self, port):
        super().__init__(f"http://{LOOPBACK}:{port}")
        self.cookies = CookieJar()
        self.http = build_opener(ProxyHandler({}), NoRedirect(), HTTPCookieProcessor(self.cookies))


def connection_url(host, port, database, *, local_db=False):
    if not 1 <= port <= 65535 or not DB_NAME.fullmatch(database):
        raise ValueError("Use a dedicated database named song_social_preview (optionally with a suffix).")
    if local_db:
        if host != LOOPBACK:
            raise ValueError("--local-db is only for a disposable PostgreSQL on 127.0.0.1.")
        tls = ""
    else:
        if not RENDER_HOST.fullmatch(host):
            raise ValueError("Enter the database's exact external Render hostname, not a connection URL.")
        tls = "?sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory"
    return f"jdbc:postgresql://{host}:{port}/{database}{tls}"


@contextmanager
def bootstrap_server(db_url, db_user, db_password):
    env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME", "SYSTEMROOT") if key in os.environ}
    env.update(DATABASE_URL=db_url, DATABASE_USERNAME=db_user, DATABASE_PASSWORD=db_password)
    cmd = [
        "java",
        "-jar",
        str(JAR),
        "--spring.config.location=classpath:/application.yml",
        "--server.address=" + LOOPBACK,
        "--server.port=0",
        "--song.access-mode=open",
        "--song.seed-demo=false",
        "--song.secure-cookies=false",
        "--spring.session.jdbc.cleanup-cron=-",
    ]
    # Do not forward raw logs to the operator: they can include connection metadata.
    with tempfile.TemporaryDirectory() as folder, tempfile.TemporaryFile() as log:
        api = subprocess.Popen(cmd, cwd=folder, env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            port = None
            for _ in range(90):
                if api.poll() is not None:
                    break
                if port is None:
                    content = os.pread(log.fileno(), 256_000, 0)
                    match = re.search(rb"Tomcat started on port ([0-9]+) \(http\)", content)
                    if match:
                        port = int(match[1])
                if port is not None:
                    try:
                        status = BootstrapClient(port).call("GET", "/status")
                    except (AssertionError, URLError, TimeoutError):
                        pass
                    else:
                        if (
                            status.get("registrationOpen") is not True
                            or status.get("demoContent") is not False
                        ):
                            raise RuntimeError(
                                "Unexpected bootstrap configuration. No editor accounts were created."
                            )
                        yield port
                        return
                time.sleep(1)
            raise RuntimeError(
                "Loopback bootstrap did not start. Check the reviewed jar and private DB/TLS access."
            )
        finally:
            if api.poll() is None:
                api.terminate()
                try:
                    api.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    api.kill()
                    api.wait()


def validate_editors(editors):
    if len(editors) != 4:
        raise ValueError("Exactly four approved accounts are required.")
    for idx, person in enumerate(editors, start=1):
        handle, display, email, password = (
            person[key] for key in ("handle", "displayName", "email", "password")
        )
        if not re.fullmatch("[a-z0-9_]{3,24}", handle) or handle.endswith("_demo"):
            raise ValueError(f"Editor {idx}: invalid or reserved handle.")
        if not 1 <= len(display) <= 60 or not 1 <= len(email) <= 254 or not EMAIL.fullmatch(email):
            raise ValueError(f"Editor {idx}: invalid display name or email.")
        if len(password) < 10 or len(password.encode("utf-8")) > 72:
            raise ValueError(
                f"Editor {idx}: password needs at least 10 characters, at most 72 UTF-8 bytes."
            )
    for key in ("handle", "email", "password"):
        if len({person[key] for person in editors}) != 4:
            raise ValueError("All four handles, emails and passwords must be distinct.")


def provision(port, editors):
    validate_editors(editors)
    visitor = BootstrapClient(port)
    # A failed previous run or any reused workspace must not silently grant more accounts.
    expected_empty = ("/users?limit=5", "/feed", "/tracks")
    if any(visitor.call("GET", path)["items"] for path in expected_empty):
        raise RuntimeError("Preview database is not empty. No editor accounts were created in this run.")
    uuids = []
    for idx, editor in enumerate(editors, start=1):
        client = BootstrapClient(port)
        try:
            user = client.call("POST", "/auth/register", editor, status=201)
            account_id = str(uuid.UUID(user["id"]))
            assert client.call("GET", "/auth/me")["id"] == account_id
            client.call("POST", "/auth/logout", status=204)
        except (AssertionError, KeyError, TypeError, ValueError, OSError, URLError):
            # Never print server bodies or private input, even on a timeout after an insert.
            raise RuntimeError(
                f"Editor {idx}: registration outcome incomplete; do not deploy. Inspect the test DB privately."
            ) from None
        uuids.append(account_id)
    if len(set(uuids)) != 4:
        raise RuntimeError("The server did not return four distinct account IDs; do not deploy.")
    return uuids


def read_secret(prompt):
    with warnings.catch_warnings():
        warnings.simplefilter("error", GetPassWarning)
        return getpass(prompt)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db-host", required=True)
    parser.add_argument("--db-port", default=5432, type=int)
    parser.add_argument("--db-name", required=True)
    parser.add_argument("--db-user", required=True)
    parser.add_argument("--local-db", action="store_true", help="Disposable localhost DB for tests only.")
    parser.add_argument("--empty-preview-db", action="store_true", required=True)
    args = parser.parse_args()
    if not (sys.stdin.isatty() and sys.stderr.isatty() and JAR.is_file()):
        parser.error("Use a private terminal with hidden input and build the reviewed Java jar first.")

    try:
        url = connection_url(args.db_host, args.db_port, args.db_name, local_db=args.local_db)
        editors = []
        for idx in range(1, 5):
            prompt = f"Editor {idx} of 4, approved workspace identity"
            editors.append(
                {
                    "handle": read_secret(prompt + " — Song Social handle: ").strip(),
                    "displayName": read_secret(prompt + " — public display name: ").strip(),
                    "email": read_secret(prompt + " — verified email: ").strip().lower(),
                    "password": read_secret(prompt + " — unique password: "),
                }
            )
        validate_editors(editors)
        with bootstrap_server(url, args.db_user, read_secret("Preview database password: ")) as port:
            uuids = provision(port, editors)
        print("SONG_PREVIEW_EDITOR_IDS=" + ",".join(uuids))
    except (ValueError, RuntimeError, GetPassWarning) as error:
        parser.exit(1, f"{error}\n")
    except (OSError, AssertionError, KeyError, KeyboardInterrupt, EOFError):
        parser.exit(
            1, "Bootstrap interrupted or incomplete. Do not deploy; inspect the preview DB privately.\n"
        )


if __name__ == "__main__":
    main()
