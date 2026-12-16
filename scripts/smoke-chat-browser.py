#!/usr/bin/env python3
"""Lost-response acceptance test for a disposable local stack only.

This creates two accounts, a feed post and two music messages. No production
services or real user data are needed. See docs/deployment.md for setup.
"""

import os
import uuid
from playwright.sync_api import sync_playwright, expect

base = "http://127.0.0.1:3000"
suffix = uuid.uuid4().hex[:8]


def button(p, label):
    return p.get_by_role("button", name=label, exact=True)


def register(browser, name, width, frames):
    page = browser.new_page(viewport={"width": width, "height": 900})
    page.set_default_timeout(10000)
    page.on("websocket", lambda socket: socket.on("framereceived", lambda frame: frames.append(frame)))
    page.on("pageerror", lambda exc: errors.append(str(exc)))
    page.route("https://**/*", lambda route: route.abort())
    page.goto(base)
    page.locator(".topbar-avatar").click()
    button(page, "Đăng ký").click()
    for k, v in {
        "displayName": name,
        "handle": name.lower() + suffix,
        "email": name + suffix + "@example.test",
        "password": "Test-user-456-" + suffix,
    }.items():
        page.locator("input[name=" + k + "]").fill(v)
    button(page, "Tạo tài khoản").click()
    expect(page.locator(".topbar-avatar")).to_have_attribute("aria-label", "Hồ sơ của tôi")
    return page


with sync_playwright() as w:
    browser = w.chromium.launch(executable_path=os.getenv("CHROMIUM_EXECUTABLE"))
    frames = []
    errors = []
    bob = register(browser, "BobUI", 360, frames)
    # A public post gives Alice a normal entry point to Bob’s profile.
    api = bob.request
    token = api.get(base + "/api/v1/auth/csrf").json()["token"]
    track = api.get(base + "/api/v1/tracks").json()["items"][0]
    r = api.post(
        base + "/api/v1/posts",
        headers={"Origin": base, "X-XSRF-TOKEN": token},
        data={"trackId": track["id"], "caption": "UI test music post"},
    )
    assert r.status == 201, r.text()
    bob.locator(".nav-item").filter(has_text="Tin nhắn").click()
    expect(bob.get_by_text("Chưa có cuộc trò chuyện")).to_be_visible()
    alice = register(browser, "AliceUI", 1280, [])
    alice.locator(".author-button").filter(has_text="@bobui" + suffix).first.click()
    button(alice, "Nhắn tin").click()
    button(alice, "Soạn tin nhắn").click()
    body = "Nhạc chiều nay"
    alice.get_by_label("Nội dung tin nhắn").fill(body)
    alice.locator(".picker-track-info").first.click()
    captured = []

    # Forward the actual POST, then discard the first response *after* commit.
    def lose_response(route):
        if route.request.method != "POST":
            return route.continue_()
        result = route.fetch()
        captured.append((route.request.post_data_json, result.status, result.json()))
        if len(captured) == 1:
            return route.abort("failed")
        return route.fulfill(response=result)

    alice.route("**/api/v1/messages/bobui" + suffix, lose_response)
    button(alice, "Gửi tin nhắn").click()
    expect(alice.get_by_text("Chưa xác nhận được tin nhắn.", exact=False)).to_be_visible()
    expect(bob.locator(".inbox-person")).to_have_count(1)
    assert "ready" in frames and frames.count("messages.changed") == 1, frames
    bob.locator(".inbox-person").click()
    expect(bob.locator(".thread-list li")).to_have_count(1)
    expect(bob.locator(".thread-list li p")).to_have_text(body)
    expect(bob.locator(".thread-list .music-attachment")).to_have_count(1)
    button(alice, "Gửi tin nhắn").click()
    expect(alice.get_by_label("Nội dung tin nhắn")).to_have_count(0)
    expect(alice.locator(".thread-list li")).to_have_count(1)
    assert [r[1] for r in captured] == [201, 200], captured
    assert captured[0][0] == captured[1][0] and captured[0][2] == captured[1][2], captured
    print("PASS lost response and retry: one saved music message, one notification")
    button(alice, "Soạn tin nhắn").click()
    alice.get_by_label("Nội dung tin nhắn").fill(body)
    alice.locator(".picker-track-info").first.click()
    button(alice, "Gửi tin nhắn").click()
    expect(alice.get_by_label("Nội dung tin nhắn")).to_have_count(0)
    expect(bob.locator(".thread-list li")).to_have_count(2)
    assert len(captured) == 3
    assert captured[2][0]["clientMessageId"] != captured[0][0]["clientMessageId"]
    assert captured[2][0]["trackId"] == captured[0][0]["trackId"]
    assert captured[2][1] == 201
    assert frames.count("messages.changed") == 2, frames
    assert bob.evaluate("document.documentElement.scrollWidth <= innerWidth")
    print("PASS intentional repeat: one new message, one new notification")
    assert not errors, errors
    browser.close()
