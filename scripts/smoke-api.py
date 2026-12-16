#!/usr/bin/env python3
"""Exercise the real HTTP API and database on a disposable local instance.

Creates three temporary test accounts, sends messages and removes the test post. Do not run this
against a production database. Uses only the Python standard library.
"""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor
from http.cookiejar import CookieJar
import json
from threading import Barrier
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlencode, urlparse
from urllib.request import HTTPCookieProcessor, Request, build_opener
import uuid


class Client:
    def __init__(self, base: str):
        self.base = base.rstrip("/") + "/api/v1"
        parsed = urlparse(base)
        self.origin = f"{parsed.scheme}://{parsed.netloc}"
        self.cookies = CookieJar()
        self.http = build_opener(HTTPCookieProcessor(self.cookies))

    def call(self, method: str, path: str, body=None, *, status=200, csrf=True):
        headers = {"Accept": "application/json"}
        if method not in {"GET", "HEAD"}:
            headers["Origin"] = self.origin
        if method not in {"GET", "HEAD"} and csrf:
            token = self.call("GET", "/auth/csrf")["token"]
            headers["X-XSRF-TOKEN"] = token
        data = None if body is None else json.dumps(body).encode()
        if data is not None:
            headers["Content-Type"] = "application/json"
        request = Request(self.base + path, data=data, headers=headers, method=method)
        try:
            response = self.http.open(request, timeout=15)
        except HTTPError as error:
            response = error
        with response:
            raw = response.read().decode()
            allowed = status if isinstance(status, tuple) else (status,)
            if response.status not in allowed:
                raise AssertionError(f"{method} {path}: expected {allowed}, got {response.status}: {raw[:400]}")
            return json.loads(raw) if raw else None


def check_websocket(anonymous, alice, bob, charlie, to_bob, origin):
    from websockets.exceptions import ConnectionClosed, InvalidStatus
    from websockets.sync.client import connect

    ticket_path = "/auth/chat-ticket"
    anonymous.call("POST", ticket_path, status=401)
    alice.call("POST", ticket_path, status=403, csrf=False)

    def protocols(ticket):
        return ["song-social.v1", "ticket." + ticket["token"]]

    def connect_ticket(ticket, allowed_origin=origin):
        return connect(ticket["url"], origin=allowed_origin, subprotocols=protocols(ticket),
                       open_timeout=5, close_timeout=1, proxy=None)

    def expect_rejected(callback, status):
        try:
            with callback():
                raise AssertionError("Unexpected WebSocket upgrade")
        except InvalidStatus as error:
            assert error.response.status_code == status, error.response.status_code

    ticket = alice.call("POST", ticket_path)
    expect_rejected(lambda: connect_ticket(ticket, "https://example.invalid"), 403)
    expect_rejected(lambda: connect(ticket["url"], origin=origin, open_timeout=5, proxy=None), 401)
    with (connect_ticket(ticket) as sender,
          connect_ticket(bob.call("POST", ticket_path)) as recipient,
          connect_ticket(charlie.call("POST", ticket_path)) as outsider):
        assert sender.subprotocol == "song-social.v1"
        assert all(socket.recv(timeout=5) == "ready" for socket in (sender, recipient, outsider))
        expect_rejected(lambda: connect_ticket(ticket), 401)
        payload = {"body": "WebSocket committed message", "clientMessageId": str(uuid.uuid4())}
        message = alice.call("POST", to_bob, payload, status=201)
        assert sender.recv(timeout=5) == "messages.changed"
        assert recipient.recv(timeout=5) == "messages.changed"
        assert any(item["id"] == message["id"] for item in alice.call("GET", to_bob)["items"])
        assert alice.call("POST", to_bob, payload) == message
        for socket in (sender, recipient, outsider):
            socket.send("ping")
            assert socket.recv(timeout=5) == "pong", "Unexpected duplicate or third-party event"
        charlie.call("POST", "/auth/logout", status=204)
        outsider.send("ping")
        try:
            outsider.recv(timeout=5)
            raise AssertionError("Socket remained authenticated after logout")
        except ConnectionClosed as error:
            assert error.rcvd is not None and error.rcvd.code == 1008


def run(base: str, websocket_origin: str | None = None) -> None:
    if urlparse(base).hostname not in {"localhost", "127.0.0.1", "::1"}:
        raise SystemExit("This smoke test is intentionally restricted to a disposable local instance.")
    anonymous, alice, bob, charlie = (Client(base) for _ in range(4))
    for attempt in range(90):
        try:
            anonymous.call("GET", "/status")
            break
        except (URLError, AssertionError, TimeoutError):
            if attempt == 89:
                raise
            time.sleep(1)

    checks = 0

    def checked(label: str):
        nonlocal checks
        checks += 1
        print(f"PASS {label}", flush=True)

    assert anonymous.call("GET", "/auth/me") is None
    tracks = anonymous.call("GET", "/tracks")["items"]
    assert tracks and all(len(track["youtubeId"]) == 11 for track in tracks)
    assert isinstance(anonymous.call("GET", "/feed")["items"], list)
    genres = anonymous.call("GET", "/tracks")["genres"]
    assert tracks[0]["genre"] in genres
    filtered = anonymous.call("GET", "/tracks?" + urlencode({"q": tracks[0]["title"], "genre": tracks[0]["genre"]}))
    assert tracks[0]["id"] in {track["id"] for track in filtered["items"]}
    assert not anonymous.call("GET", "/tracks?q=%25%25%25")["items"]
    checked("public feed and server-side catalog search")

    suffix = uuid.uuid4().hex[:10]
    alice_info = {"handle": "a_" + suffix, "displayName": "API smoke Alice", "email": f"a_{suffix}@example.test", "password": "Smoke-pass-" + suffix}
    bob_info = {"handle": "b_" + suffix, "displayName": "API smoke Bob", "email": f"b_{suffix}@example.test", "password": "Smoke-pass-" + suffix}
    anonymous.call("POST", "/auth/register", alice_info, status=403, csrf=False)
    checked("CSRF rejects unauthenticated forged registration")
    a = alice.call("POST", "/auth/register", alice_info, status=201)
    b = bob.call("POST", "/auth/register", bob_info, status=201)
    assert alice.call("GET", "/auth/me")["id"] == a["id"]
    assert bob.call("GET", "/auth/me")["id"] == b["id"]
    assert a["id"] != b["id"]
    checked("account creation and isolated cookie sessions")

    anonymous.call("GET", "/feed?tab=following", status=401)
    anonymous.call("POST", "/posts", {"caption": "unauthorized", "trackId": tracks[0]["id"]}, status=401)
    checked("authentication required for writes and personal feed")
    post = alice.call("POST", "/posts", {"caption": "Một bài hát cho buổi chiều. API integration test.", "trackId": tracks[0]["id"]}, status=201)
    assert post["author"]["id"] == a["id"] and post["passage"] is None
    path = "/posts/" + post["id"]
    bob.call("DELETE", path, status=(403, 404))
    checked("post persistence and author-only deletion")

    like1 = bob.call("POST", path + "/like")
    like2 = bob.call("POST", path + "/like")
    assert like1["liked"] and like1["likesCount"] == like2["likesCount"]
    unlike1 = bob.call("DELETE", path + "/like")
    unlike2 = bob.call("DELETE", path + "/like")
    assert not unlike2["liked"] and unlike1["likesCount"] == unlike2["likesCount"] >= 0
    checked("like and unlike are idempotent")

    comment = bob.call("POST", path + "/comments", {"body": "Cảm ơn vì đã chia sẻ."}, status=201)
    assert any(item["id"] == comment["id"] for item in anonymous.call("GET", path + "/comments")["items"])
    bob.call("POST", path + "/comments", {"body": " "}, status=400)
    music_reply = bob.call("POST", path + "/comments", {"trackId": tracks[0]["id"]}, status=201)
    assert music_reply["body"] == "" and music_reply["track"]["id"] == tracks[0]["id"]
    replies = {item["id"]: item for item in anonymous.call("GET", path + "/comments")["items"]}
    assert replies[music_reply["id"]]["track"]["id"] == tracks[0]["id"]
    checked("text and music comments persist and empty input is rejected")

    charlie_info = {**alice_info, "handle": "c_" + suffix, "email": f"c_{suffix}@example.test"}
    charlie.call("POST", "/auth/register", charlie_info, status=201)
    to_alice, to_bob = "/messages/" + a["handle"], "/messages/" + b["handle"]
    anonymous.call("GET", "/messages", status=401)
    anonymous.call("GET", to_alice, status=401)
    alice.call("POST", to_bob, {"body": "Missing CSRF"}, status=403, csrf=False)
    alice.call("POST", to_alice, {"body": "Self message"}, status=400)
    alice.call("POST", to_bob, {"body": "  "}, status=400)
    first = alice.call("POST", to_bob, {"body": "Chào Bob", "trackId": tracks[0]["id"]}, status=201)
    returned = bob.call("POST", to_alice, {"body": "Chào Alice"}, status=201)
    for client, other, other_path in ((alice, b, to_bob), (bob, a, to_alice)):
        conversations = client.call("GET", "/messages")["items"]
        assert [item["person"]["id"] for item in conversations] == [other["id"]]
        items = client.call("GET", other_path)["items"]
        assert [item["id"] for item in items] == [first["id"], returned["id"]]
        assert items[0]["track"]["id"] == tracks[0]["id"]
    assert charlie.call("GET", "/messages")["items"] == []
    assert charlie.call("GET", to_alice)["items"] == []
    assert charlie.call("GET", to_bob)["items"] == []
    checked("private inbox, two-way messages, music attachment, and third-account isolation")
    # Two independent sessions, so retries race without sharing a cookie jar or CSRF token.
    second_session = Client(base)
    second_session.call("POST", "/auth/login", {"email": alice_info["email"], "password": alice_info["password"]})
    gate = Barrier(2, timeout=10)
    payload = {"body": "Concurrent retry", "trackId": tracks[0]["id"], "clientMessageId": str(uuid.uuid4())}

    def send(client):
        gate.wait()
        return client.call("POST", to_bob, payload, status=(200, 201))

    with ThreadPoolExecutor(max_workers=2) as executor:
        sent, retry = executor.map(send, (alice, second_session))
    assert retry == sent and "clientMessageId" not in sent
    assert alice.call("POST", to_bob, payload) == sent
    assert [item["id"] for item in bob.call("GET", to_alice)["items"]] == [first["id"], returned["id"], sent["id"]]
    alice.call("POST", to_bob, {**payload, "body": "Different text"}, status=409)
    alice.call("POST", to_bob, {**payload, "trackId": tracks[1]["id"]}, status=409)
    alice.call("POST", "/messages/" + charlie_info["handle"], payload, status=409)
    assert charlie.call("GET", "/messages")["items"] == []
    assert bob.call("POST", to_alice, payload, status=201)["id"] != sent["id"]
    assert alice.call("POST", to_bob, {**payload, "clientMessageId": str(uuid.uuid4())}, status=201)["id"] != sent["id"]
    checked("concurrent message retries, sender isolation, changed content and recipient conflicts")
    if websocket_origin:
        check_websocket(anonymous, alice, bob, charlie, to_bob, websocket_origin)
        checked("authenticated WebSocket delivery after commit, single-use tickets, origin and logout")

    bob.call("POST", path + "/save", status=204)
    bob.call("POST", path + "/save", status=204)
    assert any(item["id"] == post["id"] for item in bob.call("GET", "/library")["items"])
    assert not any(item["id"] == post["id"] for item in alice.call("GET", "/library")["items"])
    bob.call("DELETE", path + "/save", status=204)
    checked("saved library is private to each account")

    playlists = "/library/playlists"
    anonymous.call("GET", playlists, status=401)
    alice.call("POST", playlists, {"name": "  "}, status=400)
    alice.call("POST", playlists, {"name": "No CSRF"}, status=403, csrf=False)
    private_list = alice.call("POST", playlists, {"name": "  Nhạc cuối ngày  "}, status=201)
    assert private_list["name"] == "Nhạc cuối ngày" and private_list["tracks"] == []
    list_path = playlists + "/" + private_list["id"]
    first_track = list_path + "/tracks/" + tracks[0]["id"]
    second_track = list_path + "/tracks/" + tracks[1]["id"]
    assert bob.call("GET", playlists)["items"] == []
    bob.call("GET", list_path, status=404)
    bob.call("PATCH", list_path, {"name": "Other owner"}, status=404)
    bob.call("POST", first_track, status=404)
    bob.call("DELETE", first_track, status=404)
    bob.call("DELETE", list_path, status=404)
    checked("playlists require login and are private for reads and writes")

    alice.call("POST", list_path + "/tracks/" + str(uuid.uuid4()), status=404)
    alice.call("POST", second_track)
    alice.call("POST", first_track)
    repeated = alice.call("POST", second_track)
    assert [track["id"] for track in repeated["tracks"]] == [tracks[1]["id"], tracks[0]["id"]]
    renamed = alice.call("PATCH", list_path, {"name": "Nhạc lúc khuya"})
    assert renamed["name"] == "Nhạc lúc khuya"
    assert alice.call("GET", list_path) == renamed
    assert alice.call("GET", playlists)["items"] == [{"id": renamed["id"], "name": renamed["name"]}]
    for _ in range(2):
        remaining = alice.call("DELETE", second_track)
        assert [track["id"] for track in remaining["tracks"]] == [tracks[0]["id"]]
    alice.call("DELETE", list_path, status=204)
    alice.call("GET", list_path, status=404)
    assert alice.call("GET", playlists)["items"] == []
    checked("playlist creation, rename, stable order, idempotent track changes and deletion")

    followed = bob.call("POST", "/users/" + a["id"] + "/follow")
    assert followed["following"]
    assert any(item["id"] == post["id"] for item in bob.call("GET", "/feed?tab=following")["items"])
    bob.call("POST", "/users/" + b["id"] + "/follow", status=400)
    unfollowed = bob.call("DELETE", "/users/" + a["id"] + "/follow")
    assert not unfollowed["following"]
    checked("following feed, unfollow, and self-follow protection")

    edited = alice.call("PATCH", "/users/me", {"displayName": "Alice Updated", "bio": "Nhạc và những câu chuyện."})
    assert edited["displayName"] == "Alice Updated"
    assert anonymous.call("GET", "/users/" + a["handle"])["bio"] == "Nhạc và những câu chuyện."
    checked("profile editing persists")

    missing = anonymous.call("GET", "/passages/search?" + urlencode({"q": "Không có đoạn đã duyệt " + suffix}))
    assert missing["items"] == [] and missing["message"]
    alice.call("POST", "/posts", {"caption": "Invalid passage", "trackId": tracks[0]["id"], "passageId": str(uuid.uuid4())}, status=(400, 404))
    checked("no fabricated passage results or untrusted passage attachment")

    alice.call("DELETE", path, status=204)
    assert all(item["id"] != post["id"] for item in anonymous.call("GET", "/users/" + a["handle"] + "/posts")["items"])
    alice.call("POST", "/auth/logout", status=204)
    assert alice.call("GET", "/auth/me") is None
    alice.call("POST", "/auth/login", {"email": alice_info["email"], "password": "incorrect-password"}, status=401)
    alice.call("POST", "/auth/login", {"email": alice_info["email"], "password": alice_info["password"]})
    assert alice.call("GET", "/auth/me")["id"] == a["id"]
    checked("deletion, logout revocation, and password login")
    print(f"PASS: {checks} real HTTP/PostgreSQL scenarios", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    parser.add_argument("--websocket-origin", help="Allowed browser origin for an optional live WebSocket check")
    args = parser.parse_args()
    run(args.base_url, args.websocket_origin)
