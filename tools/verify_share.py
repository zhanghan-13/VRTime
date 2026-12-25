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


def check_profile_filter(page, *, guest=False):
    titles = page.locator(".day-body strong")
    selected = page.locator('.play-day[aria-current="date"]' if guest else ".day h3")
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
    expect(titles).to_have_text(["Trail"])
    expect(selected).to_contain_text("20 分钟")
    if guest:
        expect(page.locator(".play-day")).to_have_count(1)
        expect(page.locator(".day-head button:visible")).to_have_count(0)
    else:
        expect(page.get_by_role("button", name="下一个游玩日")).to_be_disabled()
    assert page.locator(".hero").inner_text() == overview
    assert page.locator(".rank-list").inner_text() == ranking
    games.select_option(label="全部游戏")
    yesterday.click()
    expect(titles).to_have_text(["Trail", "<b>Game</b>"])
    expect(selected).to_contain_text("30 分钟")
    expect(page.locator(".year-count")).to_have_text("活跃 2 天")
    expect(page.locator(".calendar-total")).to_have_text("40 分钟")
    if not guest:
        page.get_by_role("button", name="下一个游玩日").click()
        expect(titles).to_have_text(["<b>Game</b>"])
        page.get_by_role("button", name="上一个游玩日").click()
        expect(titles).to_have_text(["Trail", "<b>Game</b>"])


def check_guest_timeline(page, store, root, now):
    # Eight non-consecutive days and eight applications exceed both visible lists.
    uid = store.register_user("timeline", "synthetic")["user"]["userId"]
    sessions = []
    for i in range(8):
        sessions.append({
            "sessionId": f"day-{i}", "platform": "quest", "packageName": f"test.run{i}",
            "appName": f"Run {i}", "durationMs": (40 - i * 4) * 60000,
            "startTimeMs": int((now - dt.timedelta(days=2 * i)).timestamp() * 1000),
        })
    for i in (1, 2):
        sessions.append({**sessions[i], "sessionId": f"extra-{i}", "durationMs": i * 60000,
                         "startTimeMs": sessions[5]["startTimeMs"] - i * 3600000})
    store.push_sync({"deviceId": "timeline", "sessions": sessions}, user_id=uid)
    share = store.set_share(uid, {"displayName": "足迹", "showTimes": True})
    page.set_viewport_size({"width": 1440, "height": 900})
    requests = []
    page.on("request", lambda req: requests.append(req.url.split("/day?date=")[1]) if "/day?date=" in req.url else None)
    page.goto(root + "/p/" + share["token"])
    days = page.locator(".columns > .day .play-day")
    selected = page.locator('.play-day[aria-current="date"]')
    titles = page.locator(".day-body strong:visible")
    counter = page.locator(".day-head .day-page")
    prev_page, next_page = page.locator(".day-prev"), page.locator(".day-next")
    first = [f"2026-12-{n}" for n in (20, 18, 16, 14, 12, 10)]
    last = ["2026-12-08", "2026-12-06"]

    def dates():
        return days.evaluate_all("rows => rows.map(row => row.dataset.date)")

    expect(titles).to_have_text(["Run 0"])
    assert requests == ["2026-12-20"]  # Collapsed days use calendar summaries.
    assert dates() == first
    expect(selected).to_have_attribute("data-date", "2026-12-20")
    expect(counter).to_have_text("1 / 2")
    expect(prev_page).to_have_accessible_name("游玩记录上一页")
    expect(next_page).to_have_accessible_name("游玩记录下一页")
    expect(prev_page).to_be_disabled()
    expect(days.last.locator(".play-summary")).to_contain_text("Run 5")
    days.last.locator("button.play-summary").click()
    expect(page.locator('.cell[aria-label^="2026-12-10"]')).to_have_attribute("aria-pressed", "true")
    expect(selected).to_have_attribute("data-date", "2026-12-10")
    expect(titles).to_have_text(["Run 5", "Run 2"])
    assert dates() == first
    selected.locator(".day-more").click()
    expect(titles).to_have_text(["Run 5", "Run 2", "Run 1"])

    ranking = page.locator(".rank-list > .rank-item")
    expect(page.locator(".rank-page")).to_have_text("1 / 2")
    expect(ranking.locator("strong")).to_have_text([f"Run {i}" for i in range(6)])
    expect(page.locator(".rank-prev")).to_be_disabled()
    page.locator(".rank-next").click()
    expect(page.locator(".rank-page")).to_have_text("2 / 2")
    expect(ranking.locator("strong")).to_have_text(["Run 6", "Run 7"])
    expect(ranking.first).to_contain_text("07")
    expect(page.locator(".rank-next")).to_be_disabled()
    expect(titles).to_have_text(["Run 5", "Run 2", "Run 1"])
    next_page.click()
    expect(counter).to_have_text("2 / 2")
    expect(next_page).to_be_disabled()
    expect(selected).to_have_attribute("data-date", "2026-12-08")
    expect(page.locator('.cell[aria-label^="2026-12-08"]')).to_have_attribute("aria-pressed", "true")
    expect(titles).to_have_text(["Run 6"])
    assert dates() == last
    prev_page.click()
    expect(counter).to_have_text("1 / 2")
    expect(selected).to_have_attribute("data-date", "2026-12-20")
    expect(titles).to_have_text(["Run 0"])
    assert dates() == first

    # An empty day can show a message without displacing any real day on a full page.
    page.locator('.cell[aria-label^="2026-12-19"]').click()
    expect(page.locator(".day-body .blank")).to_contain_text("这天没有游玩记录")
    expect(selected).to_have_count(0)
    expect(counter).to_have_text("1 / 2")
    assert dates() == first
    page.locator('.cell[aria-label^="2026-12-06"]').click()
    expect(counter).to_have_text("2 / 2")
    expect(selected).to_have_attribute("data-date", "2026-12-06")
    expect(titles).to_have_text(["Run 7"])
    assert dates() == last
    assert requests == ["2026-12-20", "2026-12-10", "2026-12-08", "2026-12-20", "2026-12-06"]

    games = page.locator('select[aria-label="选择游戏"]')
    games.select_option(label="Run 1")
    expect(titles).to_have_text(["Run 1"])
    assert dates() == ["2026-12-18", "2026-12-10"]
    expect(page.locator(".day-head button:visible")).to_have_count(0)
    expect(counter).not_to_be_visible()
    games.select_option(label="全部游戏")
    expect(counter).to_have_text("1 / 2")
    assert dates() == first
    expect(page.locator(".rank-page")).to_have_text("2 / 2")
    expect(ranking.locator("strong")).to_have_text(["Run 6", "Run 7"])
    page.locator(".rank-prev").click()
    expect(ranking).to_have_count(6)
    page.set_viewport_size({"width": 320, "height": 720})
    assert page.evaluate("""() => {
      const [days, games] = [...document.querySelectorAll('.columns > .panel')].map(e => e.getBoundingClientRect());
      return days.bottom < games.top && days.left === games.left && document.documentElement.scrollWidth <= innerWidth;
    }""")
    next_page.click()
    expect(titles).to_have_text(["Run 6"])
    assert dates() == last
    expect(page.locator(".rank-page")).to_have_text("1 / 2")


def check_private_years(page, *, dashboard):
    panel = page.locator(".heatmap-box" if dashboard else ".annual")
    cells = panel.locator("#hm-grid .cell" if dashboard else ".calendar .cell")
    details = page.locator("#day-list" if dashboard else ".day-body")
    year = panel.locator(".year-switch .year-value")
    games = panel.get_by_label("选择游戏")
    expect(year).to_have_text("2026 年")
    expect(panel.locator(".year-switch select")).to_have_count(0)
    expect(panel.locator(".year-switch button")).to_have_count(2)
    expect(panel.get_by_role("button", name="下一年")).to_be_disabled()
    expect(cells).to_have_count(365)
    expect(panel.locator('[aria-label^="2026-12-21"]')).to_be_disabled()
    panel.get_by_role("button", name="上一年").click()
    expect(year).to_have_text("2012 年")
    expect(panel.get_by_role("button", name="上一年")).to_be_disabled()
    expect(cells).to_have_count(366)
    expect(details).to_contain_text("Leap")
    expect(panel.locator('[aria-label^="2012-02-29"]')).to_have_attribute("aria-pressed", "true")
    games.select_option(label="Leap")
    expect(panel.locator(".year-label")).to_contain_text("2012")
    expect(panel.locator(".year-switch")).to_have_count(0)
    games.select_option(label="Trail")
    expect(panel.locator(".year-label")).to_contain_text("2026")
    expect(details).to_contain_text("Trail")
    games.select_option(label="全部游戏")
    panel.get_by_role("button", name="上一年").click()
    expect(details).to_contain_text("Leap")
    panel.get_by_role("button", name="下一年").click()
    expect(year).to_have_text("2026 年")
    expect(details).to_contain_text("<b>Game</b>")
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth")


def check_dashboard_filter(page):
    games = page.locator('.heatmap-box select[aria-label="选择游戏"]')
    expect(games.locator("option:checked")).to_have_text("全部游戏")
    assert set(games.locator("option").all_text_contents()) == {"全部游戏", "<b>Game</b>", "Trail", "Leap"}
    assert page.locator("#hm-grid .cell").count() == 365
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


def check_avatars(owner, viewer, link, directory):
    def check_image(image, color):
        expect(image).to_be_visible()
        expect(image).to_have_js_property("naturalWidth", 160)
        expect(image).to_have_js_property("naturalHeight", 160)
        # A pixel near the edge detects stretching instead of a centered square crop.
        assert image.evaluate("""img => {
          const ctx = document.createElement('canvas').getContext('2d');
          ctx.drawImage(img, 0, 0);
          return Array.from(ctx.getImageData(5, 5, 1, 1).data);
        }""") == [*color, 255]

    expect(viewer.locator(".hero .avatar")).to_have_text("旅")
    for color in [(50, 150, 90), (210, 80, 60)]:
        sample = Image.new("RGB", (320, 160), "black")
        sample.paste(color, (80, 0, 240, 160))
        sample.save(directory / "avatar.png")
        owner.locator(".vr-share input[type=file]").set_input_files(directory / "avatar.png")
        expect(owner.locator(".vs-save")).to_be_visible()
        check_image(owner.locator(".vs-avatar-preview img"), color)
        owner.click(".vs-save")
        expect(owner.locator(".vs-save")).to_be_hidden()
        check_image(owner.locator(".vs-avatar-preview img"), color)
        viewer.goto(link)
        check_image(viewer.locator(".hero .avatar img"), color)
        viewer.locator(".ranking-link").click()
        check_image(viewer.locator(".player .avatar img"), color)
        viewer.locator(".player .avatar img").click()
        expect(viewer.locator("h1")).to_have_text("旅行者")
        check_image(viewer.locator(".hero .avatar img"), color)

    owner.click(".vs-avatar-remove")
    expect(owner.locator(".vs-avatar-preview")).to_have_text("旅")
    owner.click(".vs-save")
    expect(owner.locator(".vs-save")).to_be_hidden()
    viewer.goto(link)
    expect(viewer.locator(".hero .avatar")).to_have_text("旅")


def check_hidden_game(owner, viewer, link):
    # A failed update must clear the old poster and leave unrelated edits intact.
    owner.fill("[name=nickname]", "旅行者 2")
    owner.click(".vs-privacy")
    query = owner.get_by_label("搜索游戏名称")
    query.fill("none")
    expect(owner.locator(".vs-empty")).to_have_text("没有匹配的游戏")
    query.fill("TrAiL")
    expect(owner.locator(".vs-games label:visible")).to_have_count(1)
    trail = owner.get_by_role("checkbox", name="Trail")
    owner.route("**/api/v1/share/visibility", lambda route: route.fulfill(status=503, json={}), times=1)
    trail.click()
    expect(owner.locator(".vs-result")).to_contain_text("修改结果未确认")
    assert owner.get_attribute(".vs-download", "href") is None
    # A success status without the requested visibility is not confirmation.
    owner.click(".vs-reload")
    expect(trail).not_to_be_checked()
    owner.route("**/api/v1/share/visibility", lambda route: route.fulfill(json={"games": []}), times=1)
    trail.click()
    expect(owner.locator(".vs-result")).to_contain_text("修改结果未确认")
    assert owner.get_attribute(".vs-download", "href") is None
    # Hold the old, unfiltered poster until the replacement has rendered.
    pending = []
    def hold(route):
        pending.append((route, route.fetch()))
    owner.route("**/api/v1/me/profile", hold, times=1)
    with owner.expect_request("**/api/v1/me/profile"):
        owner.click(".vs-reload")
    expect(trail).not_to_be_checked()
    with owner.expect_response("**/api/v1/me/profile") as poster:
        trail.click()
    assert poster.value.json()["summary"]["totalMs"] == 1200000
    assert [app["appName"] for app in poster.value.json()["apps"]] == ["<b>Game</b>"]
    expect(owner.locator(".vs-count")).to_have_text("已隐藏 2 款")
    owner.click(".vs-back")
    expect(owner.locator("[name=nickname]")).to_have_value("旅行者 2")
    owner.fill("[name=nickname]", "旅行者")
    expect(owner.locator(".vs-download")).to_be_visible()
    assert owner.input_value(".vs-link") == link
    owner.evaluate("window.filtered = document.querySelector('.vs-download').href")
    route, response = pending[0]
    assert response.json()["summary"]["totalMs"] == 2400000
    with owner.expect_response("**/api/v1/me/profile") as old:
        route.fulfill(response=response)
    old.value.finished()
    owner.evaluate("new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve(true))))")
    assert owner.evaluate("window.filtered === document.querySelector('.vs-download').href")
    viewer.reload()
    expect(viewer.locator(".rank-game strong")).to_have_text(["<b>Game</b>"])
    assert "Trail" not in viewer.locator("body").inner_text()
    expect(viewer.locator(".calendar-total")).to_have_text("20 分钟")
    expect(owner.locator(".rank-list")).to_contain_text("Trail")
    owner.click(".vs-privacy")
    trail.click()
    expect(owner.locator(".vs-count")).to_have_text("已隐藏 1 款")
    owner.click(".vs-back")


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
        owner = browser.new_context(**phone).new_page()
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
        assert owner.locator(".cell").count() == 365
        expect(owner.locator(".year-label")).to_contain_text("2026")
        expect(owner.locator(".year-switch")).to_have_count(0)
        assert "存量" in owner.locator(".rank-list").inner_text()
        check_profile_filter(owner)
        owner.click("#share")
        owner.wait_for_selector(".vs-image img")
        assert not store.get_share(uid)["enabled"]
        owner.fill("[name=nickname]", "旅行者")
        owner.check("[name=times]")
        assert not owner.is_checked("[name=listed]")
        owner.check("[name=listed]")
        owner.click(".vs-privacy")
        expect(owner.locator(".vs-games label")).to_have_count(3)
        assert not owner.locator(".vs-games label b").count()
        owner.get_by_role("checkbox", name="Archive").click()
        expect(owner.locator(".vs-count")).to_have_text("已隐藏 1 款")
        owner.click(".vs-back")
        assert not store.get_share(uid)["enabled"]
        expect(owner.locator("[name=listed]")).to_be_checked()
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
        check_profile_filter(viewer, guest=True)
        check_avatars(owner, viewer, link, directory)
        check_hidden_game(owner, viewer, link)

        # A sync adds a non-adjacent year, including an older game missing from 2026.
        leap = dt.datetime(2012, 2, 29, 10, tzinfo=now.tzinfo)
        store.push_sync({"deviceId": "second", "sessions": [
            {"sessionId": "leap", "appName": "Leap", "packageName": "test.leap", "durationMs": 120000,
             "platform": "pico", "startTimeMs": int(leap.timestamp() * 1000)},
            {"sessionId": "early", "appName": "<b>Game</b>", "packageName": "test.game", "durationMs": 60000,
             "platform": "quest", "startTimeMs": int(leap.timestamp() * 1000) - 60000}
        ]}, user_id=uid)
        private_calendar = owner.context.new_page()
        private_calendar.goto(root + "/mobile/")
        check_private_years(private_calendar, dashboard=False)
        assert "存量" in private_calendar.locator(".rank-list").inner_text()
        private_calendar.close()
        viewer.reload()
        viewer.wait_for_selector(".slot time")
        assert "存量" not in viewer.locator("body").inner_text()
        assert viewer.locator(".month").all_text_contents().count("1月") == 1
        assert viewer.locator(".metric strong").nth(1).inner_text() == "3 天"
        assert viewer.locator("h1").inner_text() == "旅行者"
        assert viewer.locator(".rank-game strong").first.inner_text() == "<b>Game</b>"
        assert viewer.evaluate("localStorage.length") == 0
        year = viewer.locator(".year-switch .year-value")
        games = viewer.locator('select[aria-label="选择游戏"]')
        expect(year).to_have_text("2026 年")
        expect(viewer.locator(".year-switch select")).to_have_count(0)
        expect(viewer.locator(".year-switch button")).to_have_count(2)
        expect(viewer.get_by_role("button", name="下一年")).to_be_disabled()
        viewer.click('.play-day[data-date="2026-12-19"] button.play-summary')
        games.select_option(label="Leap")
        expect(viewer.locator(".year-label")).to_contain_text("2012")
        assert not viewer.locator(".year-switch").count()
        expect(viewer.locator(".day-body strong")).to_have_text(["Leap"])
        viewer.wait_for_selector('[aria-label^="2012-02-29"][aria-pressed=true]')
        assert viewer.locator(".cell").count() == 366
        assert viewer.locator(".month").count() == 54
        assert viewer.locator(".year-count").inner_text() == "活跃 1 天"
        assert viewer.locator(".metric strong").nth(1).inner_text() == "3 天"
        assert viewer.url == link
        games.select_option(label="<b>Game</b>")
        expect(year).to_have_text("2012 年")
        expect(viewer.get_by_role("button", name="上一年")).to_be_disabled()
        expect(viewer.locator(".day-body strong")).to_have_text(["<b>Game</b>"])
        viewer.get_by_role("button", name="下一年").click()
        viewer.wait_for_selector('[aria-label^="2026-12-20"][aria-pressed=true]')
        expect(year).to_have_text("2026 年")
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
        player = viewer.get_by_role("link", name="查看旅行者的访客主页")
        expect(player.locator(".avatar")).to_have_text("旅")
        listed_link = private.public_url + player.get_attribute("href")
        assert listed_link != link
        viewer.set_viewport_size({"width": 320, "height": 720})
        assert viewer.evaluate("document.documentElement.scrollWidth <= innerWidth")
        player.locator(".avatar").click()
        expect(viewer.locator("h1")).to_have_text("旅行者")
        assert viewer.url == listed_link
        viewer.wait_for_selector(".slot time")
        viewer.go_back()
        viewer.set_viewport_size({"width": 1440, "height": 900})
        viewer.click("#games-tab")
        viewer.fill("#game-search","leap")
        viewer.locator(".game-row").click()
        viewer.locator("#detail").wait_for()
        assert viewer.locator("#game-title").inner_text() == "Leap"
        expect(player.locator(".name")).to_have_text("旅行者")
        assert private.public_url + player.get_attribute("href") == listed_link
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
        assert viewer.request.get(listed_link).status == 404
        viewer.reload()
        viewer.get_by_text("玩家仅公开了每天的合计时长。").wait_for()
        games.select_option(label="Trail")
        expect(viewer.locator(".day-body strong")).to_have_text(["Trail"])
        assert not viewer.locator(".slot time").count()
        owner.click(".vs-rotate")
        owner.wait_for_function("old => document.querySelector('.vs-open').href !== old", arg=link)
        viewer.reload()
        viewer.get_by_text("访客主页链接已失效").wait_for()
        owner.goto(root + "/")
        owner.wait_for_selector("#btn-visitor")
        owner.wait_for_selector("#hm-game")
        assert owner.locator(".heatmap-box").evaluate("el => el.scrollWidth <= el.clientWidth")
        owner.set_viewport_size({"width": 1440, "height": 900})
        check_private_years(owner, dashboard=True)
        check_dashboard_filter(owner)
        assert owner.get_attribute("#btn-visitor", "href") == private.public_url + "/p/" + store.get_share(uid)["token"]
        owner.click("#btn-share")
        expect(owner.locator(".vs-privacy")).to_contain_text("已隐藏 1 款")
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
        owner.goto(root + "/headset/")
        owner.click('button[data-tab="sync"]')
        owner.click("#btn-share")
        owner.click(".vs-privacy")
        expect(owner.get_by_role("checkbox", name="Archive")).to_be_checked()
        expect(owner.locator(".vs-games label").first).to_have_text("Archive")
        check_guest_timeline(viewer, store, private.public_url, now)
        assert not errors, errors
        print("PASS: avatars, poster, QR, copy, direct guest link, active years, game filters on three views, "
              "guest timeline and rank pagination, time privacy, hidden games, rotation, revocation, QR failure")


if __name__ == "__main__":
    main()
