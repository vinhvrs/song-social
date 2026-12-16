#!/usr/bin/env python3
"""Rehearse Song Social backups and migrations against a disposable local PostgreSQL.

Creates uniquely named test databases on loopback, never connects to a named source
database, and removes them after testing. Requires Java 21 and PostgreSQL 17+ tools.
"""

from __future__ import annotations

import argparse
from contextlib import contextmanager
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import tempfile
import time
from urllib.error import URLError
import uuid

from smoke_http import Client

ROOT = Path(__file__).resolve().parent.parent
API = ROOT / "apps/api"
JAR = API / "target/song-social-api-0.1.0.jar"
DB_PORT_DEFAULT = 5432
BACKUP_FLAGS = (
    "--format=custom",
    "--exclude-table-data=public.spring_session",
    "--exclude-table-data=public.spring_session_attributes",
)
RESTORE_FLAGS = ("--single-transaction", "--exit-on-error", "--no-owner", "--no-privileges")


class Postgres:
    def __init__(self, port: int, account: str, password: str, container: str | None):
        self.port = port
        self.account = account
        self.password = password
        self.container = container
        # Ignore inherited connection settings such as PGHOSTADDR, PGSERVICE, and PGOPTIONS.
        self.env = {key: os.environ[key] for key in ("PATH", "SYSTEMROOT") if key in os.environ}
        self.env.update(
            PGHOST="127.0.0.1",
            PGPORT=str(5432 if container else port),
            PGUSER=account,
            PGPASSWORD=password,
            PGCONNECT_TIMEOUT="5",
            PGSSLMODE="disable",
        )

    def run(self, *argv, **io_args):
        prefix = []
        env = self.env
        if self.container:
            prefix = (
                ["docker", "exec", "-i"]
                + [f"--env={key}" for key in self.env if key.startswith("PG")]
                + [self.container]
            )
            env = {**os.environ, **self.env}
        return subprocess.run([*prefix, *argv], env=env, check=True, timeout=60, **io_args)

    @contextmanager
    def fresh(self):
        name = f"song_recovery_{uuid.uuid4().hex[:12]}"
        self.run("createdb", "--maintenance-db=postgres", "--template=template0", name)
        try:
            yield name
        finally:
            self.run("dropdb", "--maintenance-db=postgres", name)

    def sql(self, name, query):
        return self.run(
            "psql",
            "--no-psqlrc",
            "--no-align",
            "--tuples-only",
            "--quiet",
            "--set=ON_ERROR_STOP=1",
            "--dbname",
            name,
            "--command",
            query,
            capture_output=True,
            text=True,
        ).stdout.strip()

    def snapshot(self, source, target):
        # Never save archives to the repository or expose their contents in logs.
        # TemporaryFile has owner-only permissions and is deleted on close.
        with tempfile.TemporaryFile() as archive:
            self.run("pg_dump", *BACKUP_FLAGS, "--dbname", source, stdout=archive)
            archive.seek(0)
            self.run("pg_restore", *RESTORE_FLAGS, "--dbname", target, stdin=archive)


@contextmanager
def running_api(pg, database, port, *settings):
    env = {key: os.environ[key] for key in ("PATH", "JAVA_HOME", "SYSTEMROOT") if key in os.environ}
    env.update(
        DATABASE_URL=f"jdbc:postgresql://127.0.0.1:{pg.port}/{database}",
        DATABASE_USERNAME=pg.account,
        DATABASE_PASSWORD=pg.password,
    )
    command = [
        "java",
        "-jar",
        str(JAR),
        "--server.address=127.0.0.1",
        f"--server.port={port}",
        "--spring.config.location=classpath:/application.yml",
        "--spring.session.jdbc.cleanup-cron=-",
        *(
            []
            if any(arg.startswith("--song.seed-demo=") for arg in settings)
            else ["--song.seed-demo=false"]
        ),
        "--song.secure-cookies=false",
        *settings,
    ]
    base = f"http://127.0.0.1:{port}"
    with tempfile.TemporaryDirectory() as directory, tempfile.TemporaryFile() as log:
        api = subprocess.Popen(command, env=env, cwd=directory, stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(60):
                if api.poll() is not None:
                    break
                try:
                    Client(base).call("GET", "/status")
                except (URLError, TimeoutError, AssertionError):
                    time.sleep(1)
                else:
                    yield base
                    return
            log.seek(max(0, log.tell() - 10_000))
            raise RuntimeError(f"Recovery test API did not start:\n{log.read().decode(errors='replace')}")
        finally:
            if api.poll() is None:
                api.terminate()
                try:
                    api.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    api.kill()
                    api.wait()


def credentials(person):
    return {"email": f"{person}@recovery.example.test", "password": "Synthetic-recovery-password"}


def login(base, person):
    client = Client(base)
    client.call("POST", "/auth/login", credentials(person))
    return client


def check_restored_data(base, fixture):
    alice = login(base, "alice")
    bob = login(base, "bob")
    assert alice.call("GET", "/auth/me")["id"] == fixture["alice"]
    assert bob.call("GET", "/auth/me")["id"] == fixture["bob"]
    assert alice.call("GET", "/feed")["items"][0]["id"] == fixture["post"]
    path = "/library/playlists/" + fixture["playlist"]
    playlist = alice.call("GET", path)
    assert playlist["name"] == "Mưa chiều" and playlist["tracks"][0]["id"] == fixture["track"]
    bob.call("GET", path, status=404)
    messages = alice.call("GET", "/messages/bob")["items"]
    assert messages[0]["id"] == fixture["old_message"] and messages[0]["body"] == "Tin nhắn trước V4"
    assert bob.call("GET", "/messages/alice")["items"] == messages
    return alice, messages


def verify_latest_schema(pg, name):
    assert pg.sql(name, "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '4' AND success") == "1"
    assert pg.sql(name, "SELECT COUNT(*) FROM direct_messages WHERE client_message_id IS NULL") == "1"


def verify_no_sessions(pg, name):
    # Check before login creates new session rows.
    assert pg.sql(name, "SELECT COUNT(*) FROM spring_session") == "0"
    assert pg.sql(name, "SELECT COUNT(*) FROM spring_session_attributes") == "0"


def run(pg):
    # Bind one port in the local ephemeral range, then reuse it for all three API processes.
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    with pg.fresh() as original, pg.fresh() as upgraded, pg.fresh() as restored, tempfile.TemporaryDirectory() as old_sql:
        # Simulate the exact Flyway schema before V4 without bringing up historical application code.
        # Schema validation is disabled only when this script runs the current API against V1–V3.
        for version in (1, 2, 3):
            (migration,) = (API / "src/main/resources/db/migration").glob(f"V{version}__*.sql")
            shutil.copy2(migration, old_sql)
        with running_api(
            pg,
            original,
            port,
            f"--spring.flyway.locations=filesystem:{old_sql}",
            "--spring.jpa.hibernate.ddl-auto=none",
        ) as base:
            assert pg.sql(original, "SELECT MAX(version) FROM flyway_schema_history WHERE success") == "3"
            alice, bob = Client(base), Client(base)
            a, b = [
                client.call(
                    "POST",
                    "/auth/register",
                    dict(credentials(person), handle=person, displayName=person.title()),
                    status=201,
                )["id"]
                for client, person in ((alice, "alice"), (bob, "bob"))
            ]
            track, old_message = str(uuid.uuid4()), str(uuid.uuid4())
            pg.sql(
                original,
                f"""
                INSERT INTO music_tracks (id, title, artist, youtube_id, genre, color)
                VALUES ('{track}', 'Synthetic track', 'Synthetic artist', '00000000000', 'Test', '#112233');
                INSERT INTO direct_messages (id, sender_id, recipient_id, body, track_id, created_at)
                VALUES ('{old_message}', '{a}', '{b}', 'Tin nhắn trước V4', '{track}', CURRENT_TIMESTAMP);
            """,
            )
            post = alice.call(
                "POST", "/posts", {"trackId": track, "caption": "Bài đăng trước V4"}, status=201
            )
            playlist = alice.call("POST", "/library/playlists", {"name": "Mưa chiều"}, status=201)["id"]
            alice.call("POST", f"/library/playlists/{playlist}/tracks/{track}")
            fixture = dict(
                alice=a, bob=b, track=track, old_message=old_message, post=post["id"], playlist=playlist
            )
            assert int(pg.sql(original, "SELECT COUNT(*) FROM spring_session_attributes")) > 0
        pg.snapshot(original, upgraded)
        verify_no_sessions(pg, upgraded)
        print("PASS V3 backup restored into an empty database without active sessions", flush=True)

        payload = {"body": "Tin nhắn sau V4", "trackId": track, "clientMessageId": str(uuid.uuid4())}
        with running_api(pg, upgraded, port) as base:
            verify_latest_schema(pg, upgraded)
            # Same URL as the original server: the old browser cookie cannot authenticate after restore.
            assert alice.call("GET", "/auth/me") is None
            sender, messages = check_restored_data(base, fixture)
            assert len(messages) == 1
            sent = sender.call("POST", "/messages/bob", payload, status=201)
            assert sender.call("POST", "/messages/bob", payload) == sent
            assert int(pg.sql(upgraded, "SELECT COUNT(*) FROM spring_session_attributes")) > 0
        print(
            "PASS normal API startup migrated V3→V4 with existing users, post, private playlist and music message",
            flush=True,
        )

        pg.snapshot(upgraded, restored)
        verify_no_sessions(pg, restored)
        with running_api(pg, restored, port) as base:
            verify_latest_schema(pg, restored)
            assert sender.call("GET", "/auth/me") is None
            sender, messages = check_restored_data(base, fixture)
            assert [item["id"] for item in messages] == [old_message, sent["id"]]
            assert sender.call("POST", "/messages/bob", payload) == sent
            assert sender.call("GET", "/messages/bob")["items"] == messages
        print(
            "PASS V4 dump/restore retained retry IDs, messages, account login and playlist privacy",
            flush=True,
        )


def restricted_preview(pg):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        port = listener.getsockname()[1]
    with pg.fresh() as db:
        people = ["editor_one", "editor_two", "editor_three", "editor_four", "outside"]
        signups = {}
        with running_api(pg, db, port, "--song.seed-demo=true") as base:
            assert Client(base).call("GET", "/status")["registrationOpen"] is True
            # Bootstrap only on this disposable, loopback-bound server.
            for name in people:
                client = Client(base)
                signups[name] = client.call(
                    "POST",
                    "/auth/register",
                    dict(credentials(name), handle=name, displayName=name),
                    status=201,
                )["id"]
            stale_outsider = login(base, "outside")
            assert stale_outsider.call("GET", "/auth/me")["id"] == signups["outside"]
        allowed = ",".join(signups[name] for name in people[:4])
        with running_api(
            pg,
            db,
            port,
            "--song.seed-demo=true",
            "--song.access-mode=restricted-preview",
            "--song.preview-editor-ids=" + allowed,
            f"--song.chat-websocket-url=ws://127.0.0.1:{port}/ws/messages",
            f"--song.chat-websocket-origins=http://127.0.0.1:{port}",
        ) as base:
            guest = Client(base)
            status = guest.call("GET", "/status")
            assert status["registrationOpen"] is False and allowed not in str(status)
            track = guest.call("GET", "/tracks")["items"][0]["id"]
            stranger = Client(base)
            stranger.call("POST", "/auth/login", credentials("outside"), status=401)
            assert stale_outsider.call("GET", "/auth/me") is None
            signup = dict(credentials("intruder"), handle="intruder", displayName="Not an editor")
            for reader in (guest, stranger, stale_outsider):
                assert reader.call("GET", "/feed")["items"]
                reader.call("POST", "/auth/register", signup, status=(401, 403))
                reader.call("GET", "/feed?tab=following", status=401)
                reader.call("GET", "/library", status=401)
                reader.call("GET", "/messages", status=401)
                reader.call("POST", "/posts", {"caption": "blocked", "trackId": track}, status=401)
                reader.call("PATCH", "/users/me", {"displayName": "blocked", "bio": ""}, status=401)
                reader.call("POST", "/messages/editor_one", {"body": "blocked"}, status=401)
                reader.call("POST", "/library/playlists", {"name": "blocked"}, status=401)
                reader.call("POST", "/auth/chat-ticket", status=401)
            assert pg.sql(db, "SELECT count(*) FROM accounts WHERE handle='intruder'") == "0"
            print(
                "PASS restricted preview: public reads, registration closed, outsider writes/login denied",
                flush=True,
            )

            editors = [login(base, name) for name in people[:4]]
            for name, editor in zip(people, editors):
                assert editor.call("GET", "/auth/me")["id"] == signups[name]
                public_post = editor.call("POST", "/posts", {"caption": name, "trackId": track}, status=201)
                editor.call("PATCH", "/users/me", {"displayName": name, "bio": "Public preview editor"})
                editor.call("POST", "/library/playlists", {"name": name}, status=201)
                editor.call("POST", "/auth/chat-ticket")
                assert any(post["id"] == public_post["id"] for post in guest.call("GET", "/feed")["items"])
            editors[0].call("POST", "/messages/editor_two", {"body": "Private preview test"}, status=201)
            editors[0].call("POST", "/messages/outside", {"body": "Not a preview editor"}, status=400)
            assert (
                editors[1].call("GET", "/messages/editor_one")["items"][0]["body"] == "Private preview test"
            )
            assert editors[2].call("GET", "/messages/editor_one")["items"] == []
            print(
                "PASS all four pre-provisioned editors can write, with private-message ownership retained",
                flush=True,
            )


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--disposable-server",
        action="store_true",
        required=True,
        help="Confirm localhost is a dev/CI PostgreSQL server with no production data.",
    )
    parser.add_argument("--port", type=int, default=DB_PORT_DEFAULT)
    parser.add_argument("--user", default=os.getenv("PGUSER") or "song_social")
    parser.add_argument(
        "--client-container", help="CI only: use clients in the PostgreSQL service container"
    )
    args = parser.parse_args()
    if not 1 <= args.port <= 65535 or not JAR.is_file():
        parser.error(
            "use a valid loopback port and build the Java jar with mvn -f apps/api/pom.xml package"
        )
    if args.client_container and not re.fullmatch("[a-f0-9]{12,64}", args.client_container):
        parser.error("expected a Docker service container ID")
    pg = Postgres(args.port, args.user, os.getenv("PGPASSWORD", ""), args.client_container)
    run(pg)
    restricted_preview(pg)
