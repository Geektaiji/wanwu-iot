#!/usr/bin/env python3
"""最终验收截图流水线（可重复跑）。

为什么用固定坐标而不是 uiautomator 找文字：
App 每秒刷新"数据 N 秒前"，uiautomator dump 一直等不到 idle 会报
"could not get idle state"，所以这里用 1080x2340@440dpi（AVD xingji_test）下的实测坐标。
换机型/改布局后需要重新量坐标。

用法：python3 tools/capture_flow.py [apk] [shots_dir]
前置：AVD 已启动；宿主跑着 tools/mock_device.py 18080（可选，用于 HTTP 段）。
"""
import os
import subprocess
import sys
import time

APK = sys.argv[1] if len(sys.argv) > 1 else "app/build/outputs/apk/release/app-release.apk"
SHOTS = sys.argv[2] if len(sys.argv) > 2 else "screenshots"
SDK = os.environ.get("ANDROID_HOME", "/home/hermes/android-sdk")
ADB = os.path.join(SDK, "platform-tools", "adb")
PKG = "com.geektaiji.c3hub"
MOCK = "http://127.0.0.1:18080"

# 1080x2340 实测坐标
BLE_BTN = (540, 1447)
WIFI_BTN = (304, 1580)
PROV_BTN = (775, 1580)
LED_OFF = (780, 792)
MOT_FWD = (230, 1120)
MOT_REV = (530, 1120)
DLG_OK = (886, 1334)
IP_FIELD = (540, 1183)
PERM_ALLOW = (540, 1197)
PERM_DENY = (540, 1511)

os.makedirs(SHOTS, exist_ok=True)


def sh(*args, timeout=120):
    return subprocess.run([ADB] + list(args), capture_output=True, text=True, timeout=timeout)


def tap(pt, wait=1.2):
    sh("shell", "input", "tap", str(pt[0]), str(pt[1]))
    time.sleep(wait)


def shot(name):
    sh("shell", "screencap", "-p", "/sdcard/%s.png" % name)
    sh("pull", "/sdcard/%s.png" % name, os.path.join(SHOTS, name + ".png"))
    print("  shot ->", name)


def type_text(s):
    sh("shell", "input", "text", s)


def clear_field():
    sh("shell", "input", "keyevent", "123")
    sh("shell", "input", "keyevent", *(["67"] * 30))


print("== 全新安装（不预授权限，data 清空）==")
sh("shell", "am", "force-stop", PKG)
sh("uninstall", PKG)
sh("logcat", "-c")
print(sh("install", APK).stdout.strip())
sh("shell", "am", "start", "-n", PKG + "/.MainActivity")
time.sleep(4)
shot("01_launch")

print("== BLE：权限弹窗 -> 拒绝 -> 明确提示 ==")
tap(BLE_BTN, 2.5)
shot("02_permission_prompt")
tap(PERM_DENY, 1.5)
shot("03_permission_denied")

print("== BLE：允许 -> 扫描列表 ==")
tap((540, 1503), 2.5)     # 状态条变 2 行后按钮下移
tap(PERM_ALLOW, 7.5)
shot("04_ble_device_list")

print("== BLE：连接假设备 -> 1/3 重连 -> 3 次后放弃 ==")
tap((540, 1098), 1.0)     # 列表第一项
time.sleep(12)
shot("05_ble_reconnect")
time.sleep(34)
shot("06_ble_giveup")

print("== WiFi 直连：默认预填热点 IP ==")
tap(WIFI_BTN, 2.0)
shot("07_ip_dialog_default_ap")
clear_field()
type_text("10.0.2.2:18080")
time.sleep(1)
shot("08_ip_dialog_filled")
tap(DLG_OK, 4.0)
shot("09_http_connected")

print("== 指令下发（mock 日志里核对 body）==")
# 先把假设备置成 LED 开 80% / 电机正转 40%，App 轮询同步后再操作，截图才有前后对比
subprocess.run(["curl", "-s", "-X", "POST", "-d", '{"cmd":"led","on":1,"pwm":80}',
                MOCK + "/api/led"], capture_output=True)
subprocess.run(["curl", "-s", "-X", "POST", "-d", '{"cmd":"motor","dir":1,"pwm":40}',
                MOCK + "/api/motor"], capture_output=True)
time.sleep(4)
tap(LED_OFF, 2.0)
shot("10_led_off")
tap(MOT_REV, 2.0)
shot("11_motor_reverse")

print("== DHT 读不到 -> -- ==")
subprocess.run(["curl", "-s", MOCK + "/api/_mock/dht0"], capture_output=True)
time.sleep(4)
shot("12_dht_missing")
subprocess.run(["curl", "-s", MOCK + "/api/_mock/dht1"], capture_output=True)
time.sleep(3)

print("== /api/scan 配网 ==")
tap(PROV_BTN, 3.0)
shot("13_wifi_scan_list")
tap((540, 1220), 2.0)     # C3-SensorHub
shot("14_wifi_pass_dialog")
tap((540, 1266), 1.0)
type_text("c3hub1234")
time.sleep(1)
shot("15_wifi_pass_filled")
tap((886, 1120), 2.0)     # 键盘弹出后"发送"上移
shot("16_wifi_sent")

print("== 不可达 IP：连续失败标红仍轮询 ==")
tap((304, 1580), 2.0)     # WiFi 直连
clear_field()
type_text("192.168.1.50")
time.sleep(1)
tap(DLG_OK, 22.0)
shot("17_wifi_fail_red")

print("== 配网在 HTTP 失败态下的报错 ==")
tap((775, 1580), 4.0)
shot("18_provision_scan_fail")

print("== 存活/崩溃检查 ==")
print("  pid:", sh("shell", "pidof", PKG).stdout.strip())
log = sh("logcat", "-d").stdout
bad = [l for l in log.splitlines() if "FATAL EXCEPTION" in l or "ANR in " + PKG in l]
print("  crash lines:", len(bad))
