"""Exercise real browser export, independent QR decoding and anonymous navigation with a temporary account."""
import datetime as dt
import os
from pathlib import Path
import tempfile
import threading
from contextlib import ExitStack
from unittest.mock import patch

from PIL import Image
from playwright.sync_api import expect, sync_playwright
import zxingcpp

from share_lan import GuestHandler, VRTimeHTTPServer, VRTimeStore


def check_profile_filter(page):
    games = page.locator('#profile select[aria-label="选择游戏"]')
    expect(games.locator("option:checked")).to_have_text("全部游戏")
    assert "Archive" not in games.locator("option").all_text_contents()
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")
    overview = page.locator(".hero").inner_text()
    ranking = page.locator(".rank-list").inner_text()
    yesterday = page.locator('.cell[aria-label^="2026-12-19"]')
    color = yesterday.evaluate("cell => cell.style.backgroundColor")
    games.select_option(label="Trail")
    expect(yesterday).to_have_attribute("aria-pressed", "true")
    assert "20 分钟" in yesterday.get_attribute("aria-label")
    assert yesterday.evaluate("cell => cell.style.backgroundColor") != color
    expect(page.locator(".year-count")).to_have_text("活跃 1 天")
    expect(page.locator(".calendar-total")).to_have_text("20 分钟")
    expect(page.locator(".day li strong")).to_have_text(["Trail"])
    expect(page.locator(".day h3")).to_contain_text("20 分钟")
    assert page.get_by_role("button", name="下一个游玩日").is_disabled()
    assert page.locator(".hero").inner_text() == overview
    assert page.locator(".rank-list").inner_text() == ranking
    games.select_option(label="全部游戏")
    yesterday.click()
    expect(page.locator(".day li strong")).to_have_text(["Trail", "<b>Game</b>"])
    expect(page.locator(".day h3")).to_contain_text("30 分钟")
    expect(page.locator(".year-count")).to_have_text("活跃 2 天")
    expect(page.locator(".calendar-total")).to_have_text("40 分钟")


def check_dashboard_filter(page):
    games = page.locator('.heatmap-box select[aria-label="选择游戏"]')
    expect(games.locator("option:checked")).to_have_text("全部游戏")
    assert set(games.locator("option").all_text_contents()) == {"全部游戏", "<b>Game</b>", "Trail"}
    assert page.locator("#hm-grid .cell").count() == 182
    games.select_option(label="Trail")
    expect(page.locator("#day-list")).to_contain_text("Trail")
    assert page.locator("#day-list .day-group-card").count() == 1
    assert page.locator("#hm-summary").inner_text() == "活跃 1 天 · 20m"
    assert "20m" in page.locator("#day-meta").inner_text()
    assert page.locator("#hm-grid .cell.selected").get_attribute("title") == "2026-12-19 · 20m"
    assert page.locator("#s-today").inner_text() == "10m"
    assert "<b>Game</b>" in page.locator("#apps-list").inner_text()
    games.select_option(label="全部游戏")
    expect(page.locator("#day-list .day-group-card")).to_have_count(2)
    assert "30m" in page.locator("#day-meta").inner_text()
    games.select_option(label="Trail")
    page.click('#filter-seg [data-mode="quest"]')
    expect(games.locator("option")).to_have_text(["全部游戏", "<b>Game</b>"])
    expect(page.locator("#day-list .day-group-card")).to_have_count(1)
    expect(page.locator("#day-list")).to_contain_text("<b>Game</b>")
    assert "Trail" not in page.locator("#day-list").inner_text()


def main():
    os.environ.pop("VRTIME_PUBLIC_URL", None)
    os.environ["VRTIME_QUIET_LOGS"] = "1"
    with ExitStack() as stack:
        directory = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        now = dt.datetime.fromisoformat("2026-12-20T11:00:00+08:00")
        stack.enter_context(patch("vrtime_server.now_ms", return_value=int(now.timestamp() * 1000)))
        store = VRTimeStore(directory / "test.db")
        uid = store.register_user("player", "synthetic")["user"]["userId"]
        store.push_sync({"deviceId": "synthetic", "sessions": [
            {"sessionId": str(i), "appName": "<b>Game</b>", "packageName": "test.game",
             "platform": "quest", "durationMs": 600000,
             "startTimeMs": int((now - dt.timedelta(days=i)).timestamp() * 1000)}
            for i in [0, 1]
        ]}, user_id=uid)
        store.push_sync({"deviceId": "second", "sessions": [
            {"sessionId": "trail", "appName": "Trail", "packageName": "test.trail", "durationMs": 1200000,
             "platform": "pico", "startTimeMs": int((now - dt.timedelta(hours=25)).timestamp() * 1000)}
        ], "baselines": [
            {"baselineId": "archive", "appName": "Archive", "packageName": "test.archive", "durationMs": 30000,
             "platform": "pico"}
        ]}, user_id=uid)
        private = stack.enter_context(VRTimeHTTPServer(("127.0.0.1", 0), store, ""))
        guest = stack.enter_context(VRTimeHTTPServer(("127.0.0.1", 0), store, ""))
        guest.RequestHandlerClass = GuestHandler
        private.public_url = f"http://127.0.0.1:{guest.server_port}"
        for server in (private, guest):
            threading.Thread(target=server.serve_forever, daemon=True).start()
            stack.callback(server.shutdown)
        pw = stack.enter_context(sync_playwright())
        browser = pw.chromium.launch(channel="chrome", headless=True)
        stack.callback(browser.close)
        phone = dict(viewport={"width": 375, "height": 820}, has_touch=True, is_mobile=True)
        owner = browser.new_page(**phone)
        viewer = browser.new_page(**phone)
        errors = []
        for page in (owner, viewer):
            page.set_default_timeout(8000)
            page.on("pageerror", lambda error: errors.append(str(error)))
        owner.on("dialog", lambda dialog: dialog.accept())
        # Isolate copy assertions from the developer's system clipboard.
        owner.add_init_script("""
          Object.defineProperty(navigator, 'clipboard', {
            value: { writeText: async value => { window.testCopy = value; } }
          });
        """)
        root = f"http://127.0.0.1:{private.server_port}"
        owner.goto(root + "/mobile/")
        owner.fill("#account", "player")
        owner.fill("#password", "synthetic")
        owner.click("button[type=submit]")
        owner.wait_for_selector(".slot time")
        assert owner.locator(".cell").count() == 182
        assert "存量" in owner.locator(".rank-list").inner_text()
        check_profile_filter(owner)
        owner.click("#share")
        owner.wait_for_selector(".vs-image img")
        assert not store.get_share(uid)["enabled"]
        owner.fill("[name=nickname]", "旅行者")
        owner.check("[name=times]")
        assert not owner.is_checked("[name=listed]")
        owner.check("[name=listed]")
        owner.click(".vs-save")
        with owner.expect_download() as download:
            owner.click(".vs-download")
        download.value.save_as(directory / "card.png")
        with Image.open(directory / "card.png") as png:
            assert png.size == (1080, 1350)
            link = zxingcpp.read_barcode(png).text
        assert link == owner.locator(".vs-open").get_attribute("href")
        assert link == private.public_url + "/p/" + store.get_share(uid)["token"]
        assert owner.input_value(".vs-link") == link
        owner.click(".vs-copy")
        assert owner.evaluate("window.testCopy") == link
        viewer.goto(link)
        viewer.wait_for_selector(".slot time")
        assert viewer.locator(".cell").count() == 365
        expect(viewer.locator(".year-label")).to_contain_text("2026")
        assert not viewer.locator(".year-switch").count()
        check_profile_filter(viewer)

        # A sync adds a non-adjacent year, including an older game missing from 2026.
        leap = dt.datetime(2012, 2, 29, 10, tzinfo=now.tzinfo)
        store.push_sync({"deviceId": "second", "sessions": [
            {"sessionId": "leap", "appName": "Leap", "packageName": "test.leap", "durationMs": 120000,
             "platform": "pico", "startTimeMs": int(leap.timestamp() * 1000)},
            {"sessionId": "early", "appName": "<b>Game</b>", "packageName": "test.game", "durationMs": 60000,
             "platform": "quest", "startTimeMs": int(leap.timestamp() * 1000) - 60000}
        ]}, user_id=uid)
        viewer.reload()
        viewer.wait_for_selector(".slot time")
        assert "存量" not in viewer.locator("body").inner_text()
        assert viewer.locator(".month").all_text_contents().count("1月") == 1
        assert viewer.locator(".metric strong").nth(1).inner_text() == "3 天"
        assert viewer.locator("h1").inner_text() == "旅行者"
        assert viewer.locator(".rank-game strong").first.inner_text() == "<b>Game</b>"
        assert viewer.evaluate("localStorage.length") == 0
        years = viewer.locator('select[aria-label="选择年份"]')
        games = viewer.locator('select[aria-label="选择游戏"]')
        assert years.input_value() == "2026"
        assert years.locator("option").evaluate_all("opts => opts.map(o => o.value)") == ["2026", "2012"]
        viewer.click('[aria-label="上一个游玩日"]')
        games.select_option(label="Leap")
        expect(viewer.locator(".year-label")).to_contain_text("2012")
        assert not viewer.locator(".year-switch").count()
        expect(viewer.locator(".day li strong")).to_have_text(["Leap"])
        viewer.wait_for_selector('[aria-label^="2012-02-29"][aria-pressed=true]')
        assert viewer.locator(".cell").count() == 366
        assert viewer.locator(".month").count() == 54
        assert viewer.locator(".year-count").inner_text() == "活跃 1 天"
        assert viewer.locator(".metric strong").nth(1).inner_text() == "3 天"
        assert viewer.url == link
        games.select_option(label="<b>Game</b>")
        years.select_option("2012")
        expect(viewer.locator(".day li strong")).to_have_text(["<b>Game</b>"])
        viewer.get_by_role("button", name="下一年").click()
        viewer.wait_for_selector('[aria-label^="2026-12-20"][aria-pressed=true]')
        assert years.input_value() == "2026"
        assert games.locator("option:checked").inner_text() == "<b>Game</b>"
        viewer.get_by_role("button", name="上一年").click()
        viewer.wait_for_selector('[aria-label^="2012-02-29"][aria-pressed=true]')
        viewer.wait_for_selector(".slot time")
        viewer.locator(".cell[aria-pressed=true]").press("ArrowUp")
        viewer.keyboard.press("Enter")
        viewer.get_by_text("这天没有游玩记录").wait_for()
        assert viewer.locator(".cell[aria-pressed=true]").get_attribute("aria-label").startswith("2012-02-28")
        viewer.set_viewport_size({"width": 320, "height": 720})
        assert viewer.evaluate("document.documentElement.scrollWidth <= innerWidth")
        viewer.set_viewport_size({"width": 1440, "height": 900})
        assert viewer.locator(".annual .scroll").evaluate("el => el.scrollWidth <= el.clientWidth")
        assert viewer.evaluate("""() => {
          const [left, right] = [...document.querySelectorAll('.columns > .panel')].map(e => e.getBoundingClientRect());
          return left.top === right.top && left.right < right.left;
        }""")
        viewer.locator(".ranking-link").click()
        viewer.get_by_text("旅行者", exact=True).wait_for()
        viewer.click("#games-tab")
        viewer.fill("#game-search","leap")
        viewer.locator(".game-row").click()
        viewer.locator("#detail").wait_for()
        assert viewer.locator("#game-title").inner_text() == "Leap"
        viewer.get_by_text("旅行者",exact=True).wait_for()
        viewer.click("#back-games")
        assert viewer.input_value("#game-search") == "leap"
        viewer.locator("#back").click()
        viewer.wait_for_selector(".year-count")
        assert viewer.url == link
        owner.uncheck("[name=listed]")
        owner.uncheck("[name=times]")
        owner.click(".vs-save")
        owner.wait_for_selector(".vs-save", state="hidden")
        assert store.leaderboard()["players"] == []
        assert owner.input_value(".vs-link") == link
        viewer.reload()
        viewer.get_by_text("玩家仅公开了每天的合计时长。").wait_for()
        games.select_option(label="Trail")
        expect(viewer.locator(".day li strong")).to_have_text(["Trail"])
        assert not viewer.locator(".slot time").count()
        owner.click(".vs-rotate")
        owner.wait_for_function("old => document.querySelector('.vs-open').href !== old", arg=link)
        viewer.reload()
        viewer.get_by_text("访客主页链接已失效").wait_for()
        owner.goto(root + "/")
        owner.wait_for_selector("#btn-visitor")
        owner.wait_for_selector(".heatmap-box select")
        assert owner.locator(".heatmap-box").evaluate("el => el.scrollWidth <= el.clientWidth")
        owner.set_viewport_size({"width": 1440, "height": 900})
        check_dashboard_filter(owner)
        assert owner.get_attribute("#btn-visitor", "href") == private.public_url + "/p/" + store.get_share(uid)["token"]
        owner.click("#btn-share")
        owner.click(".vs-stop")
        owner.get_by_text("已关闭分享，旧链接和二维码已失效。").wait_for()
        assert not owner.is_visible("#btn-visitor")
        assert not store.get_share(uid)["enabled"]
        # A link must be usable even if the QR renderer is down.
        owner.route("**/api/v1/share/qr", lambda route: route.fulfill(status=503, json={"error": "test"}))
        owner.fill("[name=nickname]", "林间")
        owner.click(".vs-publish-link")
        owner.get_by_text("访客主页链接已复制").wait_for()
        owner.get_by_text("重新生成海报").wait_for()
        copied = owner.evaluate("window.testCopy")
        assert copied == private.public_url + "/p/" + store.get_share(uid)["token"]
        assert copied == owner.get_attribute(".vs-open", "href") == owner.get_attribute("#btn-visitor", "href")
        viewer.goto(copied)
        viewer.get_by_role("heading", name="林间").wait_for()
        owner.click(".vs-close")
        with owner.expect_popup() as opened:
            owner.click("#btn-visitor")
        opened.value.get_by_role("heading", name="林间").wait_for()
        assert opened.value.url == copied
        opened.value.close()
        owner.click("#btn-share")
        owner.evaluate("""() => {
          navigator.clipboard.writeText = async () => { throw Error('test'); };
          document.execCommand = () => false;
        }""")
        owner.click(".vs-copy")
        owner.get_by_text("已选中主页链接，请手动复制。").wait_for()
        assert owner.locator(".vs-link").evaluate("el => el.value.slice(el.selectionStart, el.selectionEnd)") == copied
        owner.click(".vs-stop")
        owner.get_by_text("已关闭分享，旧链接和二维码已失效。").wait_for()
        assert not store.get_share(uid)["enabled"]
        assert not errors, errors
        print("PASS: poster, QR, copy, direct guest link, active years, game filters on three views, "
              "time privacy, rotation, revocation, QR failure")


if __name__ == "__main__":
    main()
