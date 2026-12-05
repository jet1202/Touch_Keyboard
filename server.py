#!/usr/bin/env python3
"""Touch Keyboard - PC 側サーバー (Windows)。

Android アプリから USB (adb reverse) 経由で TCP 接続を受け、
Win32 SendInput (スキャンコード) で PC にキー入力を発生させる。
外部ライブラリ不要 (Python 3.8+ 標準ライブラリのみ)。

使い方:
  1. Android で USB デバッグを有効にし、USB で PC に接続
  2. python server.py  → adb reverse を自動設定し、アプリを自動で起動する

プロトコル (TCP, 127.0.0.1 のみ):
  接続直後に双方が b"TKB1" を送る。以降はクライアント → サーバーに 3 バイト単位のコマンド:
    [op, a, b]  op の 0x80 ビット = キーリピート無効
    1/2 = スキャンコード down/up (a=scancode, b=extended)
    3/4 = 仮想キー down/up (a=vk)
    5 = 全キー解放 (マウスボタンも), 6 = ping (サーバーは同じ 3 バイトを返す)
    7 = マウス移動 (a=dx, b=dy, 符号付き), 8 = マウスボタン (a=1 左 / 2 右 / 4 中, b=1 押す / 0 離す)
    9 = ホイール (a=符号付き, 1 = 1/8 ノッチ, 正 = 上), 10 = 横ホイール (同じ単位, 正 = 右)
"""
import argparse
import asyncio
import ctypes
import os
import shutil
import socket
import subprocess
import sys
import threading
from ctypes import wintypes
from pathlib import Path

if sys.platform != "win32":
    sys.exit("このサーバーは Windows 専用です。")

MAGIC = b"TKB1"
APP_ACTIVITY = "com.touchkeyboard.app/.MainActivity"
IDLE_TIMEOUT = 8.0  # アプリは 2 秒ごとに ping を送る。途絶したら全キーを離す
DRY_RUN = False

# --------------------------------------------------------------------------
# SendInput
# --------------------------------------------------------------------------
user32 = ctypes.WinDLL("user32", use_last_error=True)
ULONG_PTR = ctypes.c_size_t

INPUT_MOUSE = 0
INPUT_KEYBOARD = 1
MOUSEEVENTF_MOVE = 0x0001
MOUSEEVENTF_WHEEL = 0x0800
MOUSEEVENTF_HWHEEL = 0x1000
# ボタン → (押す, 離す) のフラグ
MOUSE_BUTTON_FLAGS = {1: (0x0002, 0x0004), 2: (0x0008, 0x0010), 4: (0x0020, 0x0040)}
KEYEVENTF_EXTENDEDKEY = 0x0001
KEYEVENTF_KEYUP = 0x0002
KEYEVENTF_SCANCODE = 0x0008


class KEYBDINPUT(ctypes.Structure):
    _fields_ = [("wVk", wintypes.WORD), ("wScan", wintypes.WORD), ("dwFlags", wintypes.DWORD),
                ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]


class MOUSEINPUT(ctypes.Structure):
    _fields_ = [("dx", wintypes.LONG), ("dy", wintypes.LONG), ("mouseData", wintypes.DWORD),
                ("dwFlags", wintypes.DWORD), ("time", wintypes.DWORD), ("dwExtraInfo", ULONG_PTR)]


class _INPUTUNION(ctypes.Union):
    _fields_ = [("ki", KEYBDINPUT), ("mi", MOUSEINPUT)]


class INPUT(ctypes.Structure):
    _anonymous_ = ("u",)
    _fields_ = [("type", wintypes.DWORD), ("u", _INPUTUNION)]


user32.SendInput.argtypes = (wintypes.UINT, ctypes.POINTER(INPUT), ctypes.c_int)
user32.SendInput.restype = wintypes.UINT
user32.MapVirtualKeyW.argtypes = (wintypes.UINT, wintypes.UINT)
user32.MapVirtualKeyW.restype = wintypes.UINT
_INPUT_SIZE = ctypes.sizeof(INPUT)


def inject(key, up):
    """key = ("s", scancode, extended) または ("v", vk, 0)"""
    kind, code, ext = key
    if DRY_RUN:
        print(f"[dry-run] {'up  ' if up else 'down'} {kind}:{code:#04x}{' ext' if ext else ''}")
        return
    if kind == "s":
        flags = KEYEVENTF_SCANCODE | (KEYEVENTF_EXTENDEDKEY if ext else 0)
        ki = KEYBDINPUT(0, code, flags | (KEYEVENTF_KEYUP if up else 0), 0, 0)
    else:
        ki = KEYBDINPUT(code, user32.MapVirtualKeyW(code, 0), KEYEVENTF_KEYUP if up else 0, 0, 0)
    inp = INPUT(type=INPUT_KEYBOARD, ki=ki)
    if user32.SendInput(1, ctypes.byref(inp), _INPUT_SIZE) != 1:
        print(f"[warn] SendInput failed (err={ctypes.get_last_error()}). "
              "管理者権限のウィンドウには、サーバーも管理者で起動しないと入力できません。")


def inject_mouse(flags, dx=0, dy=0, data=0):
    if DRY_RUN:
        print(f"[dry-run] mouse flags={flags:#06x} dx={dx} dy={dy} data={data}")
        return
    mi = MOUSEINPUT(dx, dy, data & 0xFFFFFFFF, flags, 0, 0)
    inp = INPUT(type=INPUT_MOUSE, mi=mi)
    user32.SendInput(1, ctypes.byref(inp), _INPUT_SIZE)


def signed8(v):
    return v - 256 if v > 127 else v


def typematic():
    """Windows のキーリピート設定 (遅延, 間隔) を秒で返す。"""
    d, s = wintypes.UINT(), wintypes.DWORD()
    user32.SystemParametersInfoW(0x16, 0, ctypes.byref(d), 0)  # SPI_GETKEYBOARDDELAY
    user32.SystemParametersInfoW(0x0A, 0, ctypes.byref(s), 0)  # SPI_GETKEYBOARDSPEED
    return 0.25 * (d.value + 1), 1.0 / (2.5 + s.value * (27.5 / 31))


# --------------------------------------------------------------------------
# 1 接続ぶんのキー状態 (押しっぱなしの管理とキーリピート)
# --------------------------------------------------------------------------
class KeySession:
    def __init__(self):
        self.held = set()
        self.buttons = set()  # 押しているマウスボタン
        self.repeat_key = None
        self.repeat_task = None
        self.delay, self.interval = typematic()

    def down(self, key, repeat):
        inject(key, False)
        self.held.add(key)
        if repeat:  # 実キーボード同様、最後に押したキーだけがリピートする
            self._stop_repeat()
            self.repeat_key = key
            self.repeat_task = asyncio.ensure_future(self._repeat(key))

    def up(self, key):
        if self.repeat_key == key:
            self._stop_repeat()
        self.held.discard(key)
        inject(key, True)

    def release_all(self):
        self._stop_repeat()
        for key in list(self.held):
            inject(key, True)
        self.held.clear()
        for b in list(self.buttons):
            inject_mouse(MOUSE_BUTTON_FLAGS[b][1])
        self.buttons.clear()

    def mouse_button(self, button, down):
        flags = MOUSE_BUTTON_FLAGS.get(button)
        if not flags:
            return
        if down:
            self.buttons.add(button)
        else:
            self.buttons.discard(button)
        inject_mouse(flags[0] if down else flags[1])

    def _stop_repeat(self):
        if self.repeat_task:
            self.repeat_task.cancel()
        self.repeat_task = self.repeat_key = None

    async def _repeat(self, key):
        loop = asyncio.get_running_loop()
        t = loop.time() + self.delay
        try:
            while True:
                await asyncio.sleep(max(0.0, t - loop.time()))
                if key not in self.held:
                    return
                inject(key, False)
                t += self.interval
        except asyncio.CancelledError:
            pass


def handle_command(raw, a, b, sess, writer):
    op, repeat = raw & 0x7F, not (raw & 0x80)
    if op == 1:
        sess.down(("s", a, b & 1), repeat)
    elif op == 2:
        sess.up(("s", a, b & 1))
    elif op == 3:
        sess.down(("v", a, 0), repeat)
    elif op == 4:
        sess.up(("v", a, 0))
    elif op == 5:
        sess.release_all()
    elif op == 6:
        writer.write(bytes((6, a, b)))
    elif op == 7:
        inject_mouse(MOUSEEVENTF_MOVE, signed8(a), signed8(b))
    elif op == 8:
        sess.mouse_button(a, b == 1)
    elif op == 9:
        inject_mouse(MOUSEEVENTF_WHEEL, data=signed8(a) * 15)  # 120 (1 ノッチ) / 8
    elif op == 10:
        inject_mouse(MOUSEEVENTF_HWHEEL, data=signed8(a) * 15)


async def handle_client(reader, writer):
    sock = writer.get_extra_info("socket")
    if sock is not None:
        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    peer = writer.get_extra_info("peername")
    sess = None
    try:
        if await asyncio.wait_for(reader.readexactly(4), 5) != MAGIC:
            return
        writer.write(MAGIC)
        sess = KeySession()
        print(f"[app] 接続しました {peer}")
        buf = b""
        while True:
            chunk = await asyncio.wait_for(reader.read(4096), IDLE_TIMEOUT)
            if not chunk:
                break
            buf += chunk
            n = len(buf) - len(buf) % 3
            for i in range(0, n, 3):
                handle_command(buf[i], buf[i + 1], buf[i + 2], sess, writer)
            buf = buf[n:]
    except (asyncio.IncompleteReadError, asyncio.TimeoutError, ConnectionError, OSError):
        pass
    finally:
        if sess:
            sess.release_all()
            print(f"[app] 切断しました {peer}")
        try:
            writer.close()
        except Exception:
            pass


# --------------------------------------------------------------------------
# adb reverse 自動設定
# --------------------------------------------------------------------------
def find_adb():
    p = shutil.which("adb")
    if p:
        return p
    candidates = [Path(os.environ[e]) / "platform-tools" / "adb.exe"
                  for e in ("ANDROID_SDK_ROOT", "ANDROID_HOME") if os.environ.get(e)]
    candidates.append(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk" / "platform-tools" / "adb.exe")
    return next((str(c) for c in candidates if c.exists()), None)


def adb_watcher(port, launch, stop):
    adb = find_adb()
    if not adb:
        print("[adb] adb が見つかりません。Android SDK Platform-Tools を入れて PATH に追加してください。")
        return

    def run(*a):
        return subprocess.run([adb, *a], capture_output=True, text=True, timeout=10,
                              creationflags=subprocess.CREATE_NO_WINDOW)

    ready = set()
    while not stop.is_set():
        try:
            out = run("devices").stdout
            devices = {l.split("\t")[0] for l in out.splitlines()[1:] if l.endswith("\tdevice")}
            for d in devices - ready:
                if run("-s", d, "reverse", f"tcp:{port}", f"tcp:{port}").returncode == 0:
                    ready.add(d)
                    print(f"[adb] {d}: USB 接続を準備しました")
                    if launch:
                        run("-s", d, "shell", "am", "start", "-n", APP_ACTIVITY)
            for d in ready - devices:
                print(f"[adb] {d}: 外れました")
            ready &= devices
            for line in out.splitlines()[1:]:
                if line.endswith("\tunauthorized"):
                    print("[adb] スマホに表示された「USB デバッグを許可しますか？」で許可してください")
        except (subprocess.SubprocessError, OSError):
            pass
        stop.wait(2)


# --------------------------------------------------------------------------
async def serve(port):
    server = await asyncio.start_server(handle_client, "127.0.0.1", port)
    async with server:
        await server.serve_forever()


def main():
    global DRY_RUN
    ap = argparse.ArgumentParser(description="Touch Keyboard server")
    ap.add_argument("--port", type=int, default=8765)
    ap.add_argument("--no-launch", action="store_true", help="接続時にスマホのアプリを自動で起動しない")
    ap.add_argument("--dry-run", action="store_true", help="実際には入力せず、受信したキーを表示するだけ (動作確認用)")
    args = ap.parse_args()
    DRY_RUN = args.dry_run

    try:  # タイマー分解能を 1ms に (キーリピートの精度向上)
        ctypes.WinDLL("winmm").timeBeginPeriod(1)
    except OSError:
        pass

    print(f"Touch Keyboard サーバー起動 (port {args.port}{', dry-run' if DRY_RUN else ''})。Ctrl+C で終了")
    stop = threading.Event()
    threading.Thread(target=adb_watcher, args=(args.port, not args.no_launch, stop), daemon=True).start()
    try:
        asyncio.run(serve(args.port))
    except KeyboardInterrupt:
        pass
    finally:
        stop.set()


if __name__ == "__main__":
    main()
