#!/usr/bin/env python3
"""Process-restoration verifier compatibility entrypoint (superseded by verify-formal-process-restoration.py).

NOTE [P0-1 / P2-9]:
`ProcessRestorationActivity` is now locked down (`android:exported="false"`) and isolated
from production `EncryptedSessionStore` / `MediaCache` so external apps can never trigger
credential reads or cache-lock collisions on debug builds. Formal OS process-death
verification is superseded by `tools/verify-formal-process-restoration.py`, which drives
the real launcher `MainActivity` via `ProcessEntryApplication` private `run-as` files.

By default, invoking this script delegates directly to `verify-formal-process-restoration.py`
with the same `--adb`, `--serial`, and `--output` arguments.
"""
import argparse
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import re
import runpy
import subprocess
import sys
import threading
import time
from urllib.parse import urlsplit
import uuid
import xml.etree.ElementTree as ET

PACKAGE = "com.github.mytv.dv.rebuild"
ACTIVITY = PACKAGE + "/com.github.mytv.dv.testing.ProcessRestorationActivity"
ROOT = Path(__file__).resolve().parents[1]
FORMAL_VERIFIER = Path(__file__).resolve().with_name("verify-formal-process-restoration.py")


def run_legacy_internal_harness(args):
    if not re.fullmatch(r"emulator-\d+", args.serial):
        raise SystemExit("This verifier only accepts a dedicated Android emulator")
    args.output.mkdir(parents=True, exist_ok=True)
    evidence = {"checkpoints": {}, "processDeaths": []}
    requests = Counter()
    failure = {"search": False}
    media = (ROOT / "app/src/androidTest/assets/playback-fixture.mp4").read_bytes()

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def do_POST(self):
            self.rfile.read(int(self.headers.get("Content-Length", "0")))
            self.do_GET()

        def do_GET(self):
            path = urlsplit(self.path).path
            requests[path] += 1
            if path == "/fixture.mp4":
                start, end = 0, len(media) - 1
                match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
                if match:
                    start = int(match[1])
                    if match[2]:
                        end = min(end, int(match[2]))
                body = media[start:end + 1]
                self.send_response(206 if match else 200)
                self.send_header("Content-Type", "video/mp4")
                if match:
                    self.send_header("Content-Range", f"bytes {start}-{end}/{len(media)}")
            else:
                user = {"uid": "own", "sec_uid": "own-sec", "nickname": "Synthetic owner"}
                videos = [{"aweme_id": f"video-{i}", "desc": f"Video {i}",
                           "author": {"uid": f"author-{i}", "sec_uid": f"sec-{i}", "nickname": f"Author {i}"},
                           "video": {"play_addr": {"url_list": [endpoint + "fixture.mp4"]}}} for i in range(40)]
                data = {"status_code": 0}
                status = 200
                if path.endswith("/profile/self/"):
                    data["user"] = user
                elif path.endswith("/profile/other/"):
                    data["user"] = videos[30]["author"]
                elif path.endswith("/aweme/post/"):
                    data.update(aweme_list=[dict(videos[0], desc="Author work")], has_more=False)
                elif path.endswith("/tab/feed/") or path.endswith("/general/search/single/"):
                    data.update(aweme_list=videos, has_more=False)
                    if path.endswith("/general/search/single/") and failure["search"]:
                        status = 503
                else:
                    data["data"] = []
                body = json.dumps(data).encode()
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            try:
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    endpoint = f"http://127.0.0.1:{server.server_port}/"
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()

    def adb(*command, check=True):
        completed = subprocess.run(
            [args.adb, "-s", args.serial, *command],
            check=check,
            capture_output=True,
            text=True,
            timeout=30,
        )
        return completed.stdout.strip()

    def launch(command=None):
        parts = [
            "shell", "am", "start", "-W", "-n", ACTIVITY,
            "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER",
            "-f", "0x10200000", "--es", "endpoint", endpoint,
        ]
        if command:
            parts.extend(["--es", "command", command])
        output = adb(*parts)
        if "Error" in output or "Exception" in output or "Permission Denial" in output:
            raise AssertionError(
                "ProcessRestorationActivity is non-exported [P0-1]; "
                "use tools/verify-formal-process-restoration.py instead.\n" + output
            )

    def observe():
        launch("observe")
        return json.loads(adb("shell", "run-as", PACKAGE, "cat", "files/process-restoration-observation.json"))

    def await_state(label, predicate, timeout=20):
        deadline = time.monotonic() + timeout
        last = None
        while time.monotonic() < deadline:
            last = observe()
            if predicate(last):
                evidence["checkpoints"][label] = last
                print(label, json.dumps(last), flush=True)
                return last
            time.sleep(0.3)
        raise AssertionError(f"{label} timed out: {last}")

    def ui_tree():
        # Validate uiautomator dump exit status & fresh output marker on a unique
        # temporary path, and always remove the temporary XML file in finally.
        destination = f"/sdcard/mydv-process-{uuid.uuid4().hex}.xml"
        try:
            dump_proc = subprocess.run(
                [args.adb, "-s", args.serial, "shell", "uiautomator", "dump", destination],
                check=False,
                capture_output=True,
                text=True,
                timeout=30,
            )
            dump_output = (dump_proc.stdout or "").strip()
            if dump_proc.returncode != 0 or "UI hierchary dumped to:" not in dump_output:
                raise AssertionError(
                    f"UIAutomator dump failed (rc={dump_proc.returncode}): "
                    f"{dump_output} {(dump_proc.stderr or '').strip()}"
                )
            xml_content = adb("shell", "cat", destination)
            return ET.fromstring(xml_content)
        finally:
            adb("shell", "rm", "-f", destination, check=False)

    def activate_video():
        for _ in range(45):
            tree = ui_tree()
            focused = next((n for n in tree.iter("node") if n.get("focused") == "true"), None)
            titles = [] if focused is None else [n.get("text", "") for n in focused.iter()]
            video = next((int(t[6:]) for t in titles if re.fullmatch(r"Video \d+", t)), None)
            if video == 30:
                ET.ElementTree(tree).write(args.output / "activated-card.xml", encoding="utf-8")
                adb("shell", "input", "keyevent", "KEYCODE_DPAD_CENTER")
                return
            direction = "KEYCODE_DPAD_DOWN" if video is None or video < 30 else "KEYCODE_DPAD_LEFT"
            adb("shell", "input", "keyevent", direction)
        raise AssertionError("Video 30 not reached through directional-key navigation")

    def assert_card_focus(label):
        tree = ui_tree()
        ET.ElementTree(tree).write(args.output / f"{label}.xml", encoding="utf-8")
        focused = [n for n in tree.iter("node") if n.get("focused") == "true"]
        assert any(any(child.get("text") == "Video 30" for child in n.iter()) for n in focused), ET.tostring(tree).decode()
        print(label + ": Video 30 focused", flush=True)

    def kill_background_process(label):
        before = adb("shell", "pidof", PACKAGE)
        assert before and " " not in before
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
        deadline = time.monotonic() + 15
        while time.monotonic() < deadline:
            activities = adb("shell", "dumpsys", "activity", "activities")
            match = re.search(r"\* Hist[^\n]*ActivityRecord\{[^\n]*ProcessRestorationActivity.*?(?=ActivityRecord\{|\Z)", activities, re.S)
            if match and re.search(r"(?:mState|state)=STOPPED", match[0]) and "mHaveState=true" in match[0]:
                break
            time.sleep(0.3)
        else:
            (args.output / f"{label}-not-stopped.txt").write_text(activities)
            raise AssertionError("Activity did not reach STOPPED")
        (args.output / f"{label}-stopped.txt").write_text(activities)
        adb("shell", "am", "kill", PACKAGE)
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline and adb("shell", "pidof", PACKAGE, check=False):
            time.sleep(0.2)
        assert not adb("shell", "pidof", PACKAGE, check=False), "am kill did not terminate the process"
        evidence["processDeaths"].append({"label": label, "oldPid": int(before), "confirmedAbsent": True})
        launch()
        new_pid = int(adb("shell", "pidof", PACKAGE))
        assert new_pid != int(before)
        evidence["processDeaths"][-1]["newPid"] = new_pid

    def paused(state):
        return state["video"] == "video-30" and state["playerState"] == 3 and not state["shouldPlay"] and abs(state["position"] - 4000) < 100 and state["decodedFrames"] > 0

    try:
        adb("reverse", f"tcp:{server.server_port}", f"tcp:{server.server_port}")
        adb("install", "-r", str(ROOT / "app/build/outputs/apk/debug/app-debug.apk"))
        assert "Success" in adb("shell", "pm", "clear", PACKAGE)
        launch()
        await_state("cold", lambda s: not s["account"] and not s["savedState"])
        launch("login")
        await_state("logged-in", lambda s: s["account"] == "own" and s["items"] == 40)
        launch("search")
        source = await_state("search", lambda s: s["section"] == "SEARCH" and s["items"] == 40)
        activate_video()
        await_state("playing", lambda s: s["video"] == "video-30" and s["playerState"] == 3)
        launch("pause")
        await_state("paused", paused)
        launch("author")
        author = await_state("author", lambda s: s["author"] == "author-30" and s["items"] == 1 and s["previous"])
        kill_background_process("author-process")
        await_state("restored-author", lambda s: s["savedState"] and s["account"] == "own" and s["author"] == "author-30" and s["items"] == 1 and s["pageId"] == author["pageId"])
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        await_state("restored-source-player", lambda s: paused(s) and s["pageId"] == source["pageId"])
        failure["search"] = True
        kill_background_process("player-process")
        await_state("restore-network-error", lambda s: s["savedState"] and bool(s["restoreError"]))
        failure["search"] = False
        launch("retry")
        await_state("retried-source-player", lambda s: paused(s) and s["pageId"] == source["pageId"])
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        await_state("returned-search", lambda s: not s["video"] and s["query"] == "process restoration" and s["pageId"] == source["pageId"])
        assert_card_focus("restored-card-focus")
        assert requests["/aweme/v1/web/history/write/"] == 1
        assert requests["/aweme/v1/web/user/profile/self/"] == 3
        evidence["status"] = "passed"
    except BaseException as error:
        evidence["status"] = "failed"
        evidence["error"] = repr(error)
        raise
    finally:
        evidence["requests"] = dict(requests)
        (args.output / "result.json").write_text(json.dumps(evidence, indent=2))
        adb("shell", "am", "force-stop", PACKAGE, check=False)
        adb("shell", "run-as", PACKAGE, "rm", "-f", "files/process-restoration-observation.json", check=False)
        adb("reverse", "--remove", f"tcp:{server.server_port}", check=False)
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument(
        "--legacy-internal-harness",
        action="store_true",
        help="Attempt legacy ProcessRestorationActivity harness (non-exported in hardened debug builds; superseded by verify-formal-process-restoration.py)",
    )
    args = parser.parse_args()
    if not args.legacy_internal_harness:
        print(
            "NOTE: verify-process-restoration.py is superseded by verify-formal-process-restoration.py "
            "(ProcessRestorationActivity is locked down with android:exported=false). Delegating to formal verifier...",
            flush=True,
        )
        sys.argv = [
            str(FORMAL_VERIFIER),
            "--adb", args.adb,
            "--serial", args.serial,
            "--output", str(args.output),
        ]
        runpy.run_path(str(FORMAL_VERIFIER), run_name="__main__")
        return
    run_legacy_internal_harness(args)


if __name__ == "__main__":
    main()
