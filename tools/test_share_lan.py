import http.client
import json
import os
import tempfile
import threading
import unittest
from pathlib import Path
from unittest.mock import patch

from share_lan import GuestHandler, VRTimeHTTPServer, VRTimeStore, addresses


class LanSharingTest(unittest.TestCase):
    def test_selects_only_private_interfaces(self):
        with patch("share_lan.socket.gethostbyname_ex", return_value=("", [], [
            "127.0.0.1", "198.18.0.1", "192.168.1.3", "10.10.1.2", "1.2.3.4", "172.31.0.1"
        ])):
            self.assertEqual(["10.10.1.2", "172.31.0.1", "192.168.1.3"], addresses())

    def test_guest_cannot_use_dashboard_or_sync_even_with_valid_credentials(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict(os.environ, VRTIME_QUIET_LOGS="1"):
            store = VRTimeStore(Path(tmp) / "test.db")
            auth = store.register_user("tester", "synthetic")
            uid = auth["user"]["userId"]
            link = store.set_share(uid, {"displayName": "Player"})["token"]
            with VRTimeHTTPServer(("127.0.0.1", 0), store, "") as server:
                server.RequestHandlerClass = GuestHandler
                thread = threading.Thread(target=server.serve_forever, args=(0.02,), daemon=True)
                thread.start()

                def request(method, path, status):
                    connection = http.client.HTTPConnection(*server.server_address, timeout=5)
                    try:
                        connection.request(method, path, headers={"Authorization": "Bearer " + auth["token"]})
                        response = connection.getresponse()
                        self.assertEqual(status, response.status, path)
                        return response.read()
                    finally:
                        connection.close()

                try:
                    for path in ["/", "/mobile/", "/assets/share.js", "/api/v1/share", "/api/v1/me/profile",
                                 "/api/v1/export", "/api/v1/sync/pull", "/api/v1/auth/me"]:
                        request("GET", path, 404)
                    request("POST", "/api/v1/share", 404)
                    request("DELETE", "/api/v1/share", 404)
                    request("GET", "/p/" + link, 200)
                    request("GET", "/leaderboard/", 200)
                    self.assertEqual([], json.loads(request("GET", "/api/v1/leaderboard", 200))["players"])
                    request("POST", "/api/v1/leaderboard", 404)
                    for path in ["/assets/profile.js", "/assets/icon.svg", "/favicon.ico", "/apple-touch-icon.png"]:
                        self.assertTrue(request("GET", path, 200))
                    data = json.loads(request("GET", "/api/v1/public/" + link, 200))
                    self.assertEqual("Player", data["displayName"])
                    request("GET", "/api/v1/public/" + link + "/day?date=" + data["today"], 200)
                    store.revoke_share(uid)
                    request("GET", "/p/" + link, 404)
                finally:
                    server.shutdown()
                    thread.join(2)
