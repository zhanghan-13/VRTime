"""Exercise the headset layout in Chrome against a temporary, loopback-only VRTime server."""
import datetime as dt
import os
import tempfile
import threading
from contextlib import ExitStack
from pathlib import Path
from unittest.mock import patch

from playwright.sync_api import expect, sync_playwright

from share_lan import VRTimeHTTPServer, VRTimeStore


def main():
    os.environ.pop("VRTIME_PUBLIC_URL", None)
    os.environ["VRTIME_QUIET_LOGS"] = "1"
    with ExitStack() as stack:
        directory = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        store = VRTimeStore(directory / "test.db", tz_offset_minutes=480)
        uid = store.register_user("player", "synthetic")["user"]["userId"]
        today = dt.datetime.fromisoformat("2026-12-20T10:00:00+08:00")
        stack.enter_context(patch("vrtime_server.now_ms", return_value=int(today.timestamp() * 1000)))
        # Deliberately give each sort mode a different winner.
        games = [("Summit", 2, 80), ("Orbit <b>VR</b>", 1, 20), ("Orbit <b>VR</b>", 1, 10), ("River", 0, 15)]
        store.push_sync({
            "device": {"deviceId": "synthetic", "deviceName": "PICO Test", "platform": "pico"},
            "sessions": [
                {"sessionId": str(i), "appName": name, "packageName": "test." + name.split()[0].lower(),
                 "durationMs": minutes * 60000,
                 "startTimeMs": int((today - dt.timedelta(days=days, hours=i)).timestamp() * 1000)}
                for i, (name, days, minutes) in enumerate(games)
            ],
        }, user_id=uid)
        server = stack.enter_context(VRTimeHTTPServer(("127.0.0.1", 0), store, ""))
        threading.Thread(target=server.serve_forever, daemon=True).start()
        stack.callback(server.shutdown)
        pw = stack.enter_context(sync_playwright())
        browser = pw.chromium.launch(channel="chrome", headless=True)
        stack.callback(browser.close)
        page = browser.new_page(viewport={"width": 1600, "height": 900}, timezone_id="UTC")
        page.set_default_timeout(8000)
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        root = f"http://127.0.0.1:{server.server_port}"
        page.goto(root + "/")
        page.fill("#login-account", "player")
        page.fill("#login-password", "synthetic")
        page.click("#btn-auth-submit")
        page.wait_for_selector("#btn-logout")
        session = page.evaluate("localStorage.getItem('vrtime_token')")
        assert session
        link = page.locator('a[href="/mobile/"] + a[href="/headset/"]')
        expect(link).to_have_text("头显版")
        link.click()
        page.wait_for_url(root + "/headset/")
        expect(page.locator(".grid-col .cell")).to_have_count(365)
        expect(page.locator(".year-label")).to_contain_text("2026")
        expect(page.locator(".year-switch")).to_have_count(0)
        assert page.evaluate("localStorage.getItem('vrtime_token')") == session
        yesterday = (today - dt.timedelta(days=1)).date()
        page.locator(f'.grid-col .cell[title^="{yesterday}"]').click()
        expect(page.locator(".day-group-head")).to_contain_text("Orbit <b>VR</b>")
        page.click(".day-group-head")
        page.click("#day-list .day-detail-link")
        detail = page.locator("#hs-detail")
        expect(detail).to_be_visible()
        expect(detail).to_contain_text("Orbit <b>VR</b>")
        expect(detail).to_contain_text("09:00")
        rows = page.locator("#hs-list button")
        expect(rows.first).to_contain_text("Summit")
        page.get_by_text("按游玩次数", exact=True).click()
        expect(rows.first).to_contain_text("Orbit")
        page.get_by_text("按最近游玩", exact=True).click()
        expect(rows.first).to_contain_text("River")
        rows.first.click()
        expect(detail).to_contain_text("River")
        page.fill("#hs-search", "no-such-game")
        expect(rows).to_have_count(0)
        expect(detail).to_be_empty()
        page.fill("#hs-search", "test.summit")
        expect(rows).to_have_count(1)
        expect(detail).to_contain_text("Summit")
        page.click("#hs-merge")
        expect(page.locator("#gm-title")).to_have_text("Summit")
        page.click("#game-modal .close-btn")
        page.fill("#hs-search", "")
        page.click('#filter-seg button[data-mode="quest"]')
        expect(rows).to_have_count(0)
        expect(detail).to_be_empty()
        page.click('#filter-seg button[data-mode="pico"]')
        expect(rows).to_have_count(3)
        page.click('nav button[data-tab="overview"]')
        page.select_option("#hm-game", label="Summit")
        expect(page.locator(".day-group-head")).to_contain_text("Summit")
        page.locator("#apps-list button").first.click()
        expect(detail).to_be_visible()
        expect(detail).to_contain_text("Summit")

        leap = dt.datetime.fromisoformat("2020-02-29T10:00:00+08:00")
        store.push_sync({"device": {"deviceId": "synthetic", "deviceName": "PICO Test", "platform": "pico"}, "sessions": [
            {"sessionId": "old", "packageName": "test.summit", "appName": "Summit", "platform": "pico",
             "durationMs": 120000, "startTimeMs": int(leap.timestamp() * 1000)}
        ]}, user_id=uid)
        page.reload()
        page.get_by_role("button", name="上一年").click()
        expect(page.locator(".grid-col .cell")).to_have_count(366)
        expect(page.locator("#day-heading")).to_contain_text("2020-02-29")
        expect(page.locator("#hm-summary")).to_contain_text("活跃 1 天 · 2m")
        page.select_option("#hm-game", label="River")
        expect(page.locator(".year-label")).to_contain_text("2026")
        expect(page.locator("#day-heading")).to_contain_text("2026-12-20")
        page.select_option("#hm-game", label="全部游戏")
        expect(page.locator(".year-switch .year-value")).to_have_text("2026 年")
        expect(page.locator(".year-switch select")).to_have_count(0)
        expect(page.locator(".year-switch button")).to_have_count(2)
        expect(page.get_by_role("button", name="下一年")).to_be_disabled()

        page.set_viewport_size({"width": 375, "height": 812})
        for label in ("总览热力图", "应用时长", "关于", "账号与同步"):
            tab = page.locator("nav button", has_text=label)
            tab.click()
            expect(tab).to_have_attribute("aria-pressed", "true")
            assert page.evaluate("""() => [document.documentElement, document.querySelector('#hs-main section:not([hidden])')]
                .every(el => el.scrollWidth <= el.clientWidth)"""), label
        expect(page.locator("#hs-devices")).to_contain_text("PICO Test")
        page.click("#btn-logout")
        assert not page.evaluate("localStorage.getItem('vrtime_token')")
        for text in ("Summit", "Orbit", "River", "PICO Test"):
            expect(page.locator("body")).not_to_contain_text(text)
        assert not errors, errors
        print("PASS: headset entry, session, calendar, game detail, sorting, search, narrow tabs, logout")


if __name__ == "__main__":
    main()
