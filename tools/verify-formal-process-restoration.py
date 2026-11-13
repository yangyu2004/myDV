#!/usr/bin/env python3
"""Verify real process death through MainActivity on a dedicated emulator.

Installs the existing debug APK and clears ONLY its development package. Uses
synthetic HTTP/media, native keyboard navigation and private read-only observations.
No instrumentation remains in the target process. No physical devices accepted.
"""
import argparse
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import subprocess
import threading
import time
from urllib.parse import parse_qs, urlsplit
import uuid
import xml.etree.ElementTree as ET

PACKAGE = "com.github.mytv.dv.rebuild"
ACTIVITY = PACKAGE + "/com.github.mytv.dv.app.MainActivity"
ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", args.serial):
        parser.error("Only a dedicated emulator is supported")
    args.output.mkdir(parents=True, exist_ok=True)
    evidence = {"checkpoints": {}, "processDeaths": []}
    requests = Counter()
    contract_errors = []
    failure = {"feed": False}
    media = (ROOT / "app/src/androidTest/assets/playback-fixture.mp4").read_bytes()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_POST(self):
            self.rfile.read(int(self.headers.get("Content-Length", "0")))
            self.do_GET()

        def do_GET(self):
            url = urlsplit(self.path)
            path = url.path
            requests[path] += 1
            status, content_type, headers = 200, "application/json", {}
            if path == "/fixture.mp4":
                start, end = 0, len(media) - 1
                match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
                if match:
                    start = int(match[1])
                    if match[2]:
                        end = min(end, int(match[2]))
                    headers["Content-Range"] = f"bytes {start}-{end}/{len(media)}"
                body, status, content_type = media[start:end + 1], 206 if match else 200, "video/mp4"
            elif path == "/ttwid/union/register/":
                if self.headers.get("Cookie"):
                    contract_errors.append("Registration carried account Cookie")
                body = b'{"ttwid":"synthetic-formal-ttwid"}'
            elif path == "/":
                if "ttwid=synthetic-formal-ttwid" not in self.headers.get("Cookie", ""):
                    contract_errors.append("Landing did not receive browser registration")
                body = b'<script>{"user_unique_id":"24680","msToken":"synthetic-html-token"}</script>'
                content_type = "text/html"
                headers["Set-Cookie"] = "msToken=synthetic-response-token; Path=/; Secure"
            else:
                query = parse_qs(url.query)
                if not query.get("a_bogus") or query.get("webid") != ["24680"]:
                    contract_errors.append("Business request missing signature or webid: " + path)
                if "msToken=synthetic-response-token" not in self.headers.get("Cookie", ""):
                    contract_errors.append("Business request missing response token: " + path)
                videos = [{"aweme_id": f"video-{i}", "desc": f"Video {i}",
                           "author": {"uid": f"author-{i}", "sec_uid": f"sec-{i}", "nickname": f"Author {i}"},
                           "video": {"play_addr": {"url_list": [endpoint + "fixture.mp4"]}}} for i in range(40)]
                data = {"status_code": 0}
                if path.endswith("/profile/self/"):
                    data["user"] = {"uid": "own", "sec_uid": "own-sec", "nickname": "Synthetic owner"}
                elif path.endswith("/profile/other/"):
                    data["user"] = videos[30]["author"]
                elif path.endswith("/aweme/post/"):
                    data.update(aweme_list=[dict(videos[0], desc="Author work")], has_more=False)
                elif path.endswith("/tab/feed/"):
                    data.update(aweme_list=videos, has_more=False)
                    if failure["feed"]:
                        status = 503
                elif path.endswith("/aweme/detail/"):
                    data["aweme_detail"] = videos[30]
                elif path.endswith("/history/write/"):
                    data["saved"] = True
                elif "danmaku" in path:
                    data["data"] = []
                else:
                    status = 404
                    contract_errors.append("Unexpected endpoint: " + path)
                body = json.dumps(data).encode()
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            for name, value in headers.items():
                self.send_header(name, value)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            try:
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    endpoint = f"http://127.0.0.1:{server.server_port}/"
    server_thread = threading.Thread(target=server.serve_forever, daemon=True)
    server_thread.start()

    def adb(*command, check=True, input_text=None):
        result = subprocess.run([args.adb, "-s", args.serial, *command], check=check,
                                input=input_text, capture_output=True, text=True, timeout=30)
        return result.stdout.strip()

    def key(name):
        adb("shell", "input", "keyevent", "KEYCODE_" + name)

    def launch():
        result = adb("shell", "am", "start", "-W", "-n", ACTIVITY, "-a", "android.intent.action.MAIN",
                     "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000")
        if "Error" in result or "Exception" in result:
            raise AssertionError(result)

    def observe():
        request_id = uuid.uuid4().hex
        adb("shell", "run-as", PACKAGE, "sh", "-c", "'cat > files/formal-entry-observe.request'", input_text=request_id)
        deadline = time.monotonic() + 4
        while time.monotonic() < deadline:
            raw = adb("shell", "run-as", PACKAGE, "cat", "files/formal-entry-observation.json", check=False)
            if raw:
                state = json.loads(raw)
                if state.get("observationId") == request_id:
                    return state
            time.sleep(0.1)
        raise AssertionError("No fresh debug observation; request does not mutate app state")

    def await_state(label, predicate, timeout=25):
        deadline, last = time.monotonic() + timeout, None
        while time.monotonic() < deadline:
            last = observe()
            if predicate(last):
                evidence["checkpoints"][label] = last
                print(label, json.dumps(last), flush=True)
                return last
            time.sleep(0.2)
        raise AssertionError(f"{label} timed out: {last}")

    def ui_tree():
        # A failed UIAutomator dump may exit 0 and leave a previous XML file.
        # Never interpret that old file as the current foreground window.
        destination = f"/sdcard/mydv-formal-{uuid.uuid4().hex}.xml"
        try:
            result = adb("shell", "uiautomator", "dump", destination)
            if "UI hierchary dumped to:" not in result:
                raise AssertionError("UIAutomator did not produce a fresh hierarchy: " + result)
            return ET.fromstring(adb("shell", "cat", destination))
        finally:
            adb("shell", "rm", "-f", destination, check=False)

    def await_player_input_surface():
        # UIAutomator can return a null root for the native playback surface.
        # A Dialog owns another Window; check the Activity Window itself instead.
        await_state("player-input-ready", lambda s: is_paused(s) and s["activityWindowFocused"])
        (args.output / "player-input-window.txt").write_text(adb("shell", "dumpsys", "window", "windows"))

    def focused_texts(tree):
        return [child.get("text", "") for node in tree.iter("node") if node.get("focused") == "true" for child in node.iter()]

    def activate_label(label):
        for _ in range(18):
            tree = ui_tree()
            if label in focused_texts(tree):
                key("DPAD_CENTER")
                return
            key("TAB")
        ET.ElementTree(tree).write(args.output / "unreachable-label.xml", encoding="utf-8")
        raise AssertionError("Keyboard focus did not reach: " + label)

    def activate_video():
        for _ in range(45):
            tree = ui_tree()
            video = next((int(t[6:]) for t in focused_texts(tree) if re.fullmatch(r"Video \d+", t)), None)
            if video == 30:
                ET.ElementTree(tree).write(args.output / "activated-card.xml", encoding="utf-8")
                key("DPAD_CENTER")
                return
            key("DPAD_DOWN" if video is None or video < 30 else "DPAD_LEFT")
        raise AssertionError("Video 30 not reached with remote direction keys")

    def kill_background_process(label):
        old_pid = adb("shell", "pidof", PACKAGE)
        assert old_pid and " " not in old_pid
        key("HOME")
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            activities = adb("shell", "dumpsys", "activity", "activities")
            record = re.search(r"\* Hist[^\n]*ActivityRecord\{[^\n]*com.github.mytv.dv.app.MainActivity.*?(?=ActivityRecord\{|\Z)", activities, re.S)
            if record and re.search(r"(?:mState|state)=STOPPED", record[0]) and "mHaveState=true" in record[0]:
                break
            time.sleep(0.2)
        else:
            raise AssertionError("Formal Activity not STOPPED with saved state")
        (args.output / f"{label}-stopped.txt").write_text(activities)
        adb("shell", "am", "kill", PACKAGE)
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline and adb("shell", "pidof", PACKAGE, check=False):
            time.sleep(0.2)
        assert not adb("shell", "pidof", PACKAGE, check=False), "Target process still exists"
        entry = {"label": label, "oldPid": int(old_pid), "confirmedAbsent": True}
        evidence["processDeaths"].append(entry)
        launch()
        entry["newPid"] = int(adb("shell", "pidof", PACKAGE))
        assert entry["newPid"] != entry["oldPid"]

    def is_paused(state):
        return state["video"] == "video-30" and state["playerState"] == 3 and not state["shouldPlay"] and state["decodedFrames"] > 0 and not state["detailVisible"]

    try:
        adb("reverse", f"tcp:{server.server_port}", f"tcp:{server.server_port}")
        assert "Success" in adb("install", "-r", str(ROOT / "app/build/outputs/apk/debug/app-debug.apk"))
        assert "Success" in adb("shell", "pm", "clear", PACKAGE)
        adb("shell", "run-as", PACKAGE, "mkdir", "-p", "files")
        adb("shell", "run-as", PACKAGE, "sh", "-c", "'cat > files/formal-entry-endpoint.txt'", input_text=endpoint)
        launch()
        await_state("cold", lambda s: not s["account"] and not s["savedState"])
        activate_label("登录")
        adb("shell", "input", "text", "sessionid=synthetic-formal-process")
        key("ENTER")
        source = await_state("logged-in", lambda s: s["account"] == "own" and s["items"] == 40)
        activate_video()
        await_state("playing", lambda s: s["video"] == "video-30" and s["playerState"] == 3 and s["shouldPlay"])
        key("DPAD_CENTER")
        await_state("paused", is_paused)
        key("DPAD_RIGHT")
        paused = await_state("seek-paused", lambda s: is_paused(s) and s["position"] >= 5000)
        key("MENU")
        activate_label("视频详情")
        activate_label("查看 Author 30 的作品")
        author = await_state("author", lambda s: s["author"] == "author-30" and s["previous"] and s["items"] == 1)
        kill_background_process("author-process")
        await_state("restored-author", lambda s: s["savedState"] and s["account"] == "own" and s["author"] == "author-30" and s["pageId"] == author["pageId"] and s["items"] == 1)
        key("BACK")
        await_state("restored-source-player", lambda s: is_paused(s) and s["pageId"] == source["pageId"] and abs(s["position"] - paused["position"]) < 100)
        failure["feed"] = True
        kill_background_process("player-process")
        await_state("restore-network-error", lambda s: s["savedState"] and bool(s["restoreError"]))
        failure["feed"] = False
        activate_label("重试")
        await_state("retried-source-player", lambda s: is_paused(s) and s["pageId"] == source["pageId"] and abs(s["position"] - paused["position"]) < 100)
        # Verify the actual input surface as well as the restored player state.
        await_player_input_surface()
        key("BACK")
        await_state("returned-recommendations", lambda s: not s["video"] and s["section"] == "RECOMMENDED" and s["pageId"] == source["pageId"])
        tree = ui_tree()
        ET.ElementTree(tree).write(args.output / "restored-card-focus.xml", encoding="utf-8")
        assert "Video 30" in focused_texts(tree), "Original card did not regain keyboard focus"
        assert requests["/aweme/v1/web/history/write/"] == 1, requests
        assert requests["/aweme/v1/web/user/profile/self/"] == 3, requests
        assert requests["/"] == 3, requests
        assert requests["/ttwid/union/register/"] == 1, requests
        assert not contract_errors, contract_errors
        evidence["status"] = "passed"
    except BaseException as error:
        evidence["status"], evidence["error"] = "failed", repr(error)
        raise
    finally:
        evidence["requests"], evidence["contractErrors"] = dict(requests), contract_errors
        (args.output / "result.json").write_text(json.dumps(evidence, indent=2))
        adb("shell", "am", "force-stop", PACKAGE, check=False)
        adb("shell", "run-as", PACKAGE, "rm", "-f", "files/formal-entry-endpoint.txt", "files/formal-entry-observe.request", "files/formal-entry-observation.json", check=False)
        adb("reverse", "--remove", f"tcp:{server.server_port}", check=False)
        server.shutdown()
        server.server_close()
        server_thread.join(timeout=5)


if __name__ == "__main__":
    main()
