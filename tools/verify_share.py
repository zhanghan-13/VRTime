"""Exercise real browser export, independent QR decoding and anonymous navigation with a temporary account."""
import datetime as dt
import os
from pathlib import Path
import tempfile
import threading
from contextlib import ExitStack

from PIL import Image
from playwright.sync_api import sync_playwright
import zxingcpp

from share_lan import GuestHandler, VRTimeHTTPServer, VRTimeStore


def main():
    os.environ.pop("VRTIME_PUBLIC_URL", None)
    os.environ["VRTIME_QUIET_LOGS"] = "1"
    with ExitStack() as stack:
        directory = Path(stack.enter_context(tempfile.TemporaryDirectory()))
        store = VRTimeStore(directory / "test.db")
        uid = store.register_user("player", "synthetic")["user"]["userId"]
        now = dt.datetime.now(dt.timezone(dt.timedelta(hours=8))).replace(hour=11, minute=0)
        store.push_sync({"deviceId": "synthetic", "sessions": [
            {"sessionId": str(i), "appName": "<b>Game</b>", "packageName": "test.game",
             "platform": "quest", "durationMs": 600000,
             "startTimeMs": int((now - dt.timedelta(days=i)).timestamp() * 1000)}
            for i in [0, 1]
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
        owner.click("#share")
        owner.wait_for_selector(".vs-image img")
        assert not store.get_share(uid)["enabled"]
        owner.fill("[name=nickname]", "旅行者")
        owner.check("[name=times]")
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
        assert viewer.locator(".cell").count() == 182
        assert viewer.locator("h1").inner_text() == "旅行者"
        assert viewer.locator(".rank-game strong").inner_text() == "<b>Game</b>"
        assert viewer.evaluate("localStorage.length") == 0
        viewer.click('[aria-label="上一个游玩日"]')
        viewer.wait_for_selector(".slot time")
        viewer.set_viewport_size({"width": 320, "height": 720})
        assert viewer.evaluate("document.documentElement.scrollWidth <= innerWidth")
        viewer.set_viewport_size({"width": 1440, "height": 900})
        assert viewer.evaluate("""() => {
          const [left, right] = [...document.querySelectorAll('.columns > .panel')].map(e => e.getBoundingClientRect());
          return left.top === right.top && left.right < right.left;
        }""")
        owner.uncheck("[name=times]")
        owner.click(".vs-save")
        owner.wait_for_selector(".vs-save", state="hidden")
        viewer.reload()
        viewer.get_by_text("玩家仅公开了每天的合计时长。").wait_for()
        assert not viewer.locator(".slot time").count()
        owner.click(".vs-rotate")
        owner.wait_for_function("old => document.querySelector('.vs-open').href !== old", arg=link)
        viewer.reload()
        viewer.get_by_text("访客主页链接已失效").wait_for()
        owner.goto(root + "/")
        owner.wait_for_selector("#btn-visitor")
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
        print("PASS: poster, QR, copy, direct guest link, desktop and mobile, time privacy, rotation, revocation, QR failure")


if __name__ == "__main__":
    main()
