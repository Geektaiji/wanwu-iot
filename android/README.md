# 万物互联 · WanWu IoT

一块 **ESP32-C3 SuperMini** 的温湿度 / 灯 / 电机 控制 App。
三种通道任选：**蓝牙（近场）**、**局域网 HTTP**、**公网中继（人在外面也能控）**。

纯 Android framework 实现，零第三方依赖（不引 AndroidX / OkHttp / Kotlin），APK 只有 300 多 KB。

> 本目录是 monorepo 里的**手机端**。整体架构、固件与中继服务见 [根 README](../README.md)。

![图标](docs/icon_512.png)

## 功能

| 模块 | 说明 |
|---|---|
| 温湿度 | DHT11，RMT 硬件捕获；读失败如实显示 `--`，不编数字 |
| 灯 | 开关 + 0~100% 亮度（LEDC PWM） |
| 电机 | L9110H 双输入直驱，正转 / 反转 / 0~100% 调速 |
| 配网 | 设备开**开放热点**（无密码）→ App 下发 SSID/密码 → 拿到 IP 后热点自动关闭 |
| 远程控制 | 设备主动长轮询云端中继，家里没有公网 IP 也能从 4G 控制 |
| 检查更新 | 应用内读取 `latest.json` → 下载 APK → 拉起系统安装器 |

## 架构

```
             ┌──────────┐   BLE GATT（近场，无需网络）
             │          │◀──────────────────────────────┐
  ESP32-C3   │ 设备固件  │   HTTP :80（同一局域网）        │
  家里/WiFi  │          │◀──────────────────────┐       │
             └────┬─────┘                       │       │
                  │ ① 每 2s POST 状态            │       │
                  │ ② 长轮询取命令 (wait=15)      │       │
                  ▼                              │       │
          ┌───────────────┐                      │       │
          │ 云端中继 relay │  HTTPS               │       │
          │  (VPS c3relay)│◀─────────────────────┴───────┘
          └───────┬───────┘        手机 App
                  ▲  ③ GET /app/<id>/status
                  └──④ POST /app/<id>/cmd
```

设备**出站**连接中继，所以不需要公网 IP、不需要端口映射、不需要 DDNS——天然穿 NAT。

## 三通道对比

| 通道 | 前提 | 延迟 | 用途 |
|---|---|---|---|
| BLE | 手机在设备 10 米内 | < 100 ms | 首次配网、近场调试 |
| 局域网 | 手机和设备在同一 WiFi | ~2 s 轮询 | 家里日常使用 |
| 公网中继 | 设备能上外网 | ~2 s（长轮询） | 人在外面 |

远程控制首次使用必须先用 BLE 连一次设备：App 会从设备状态里取到 `id`（MAC）和访问 `token` 存进本地，之后才认识"这是我家那台"。

## 协议

命令体在三种通道上完全一致：

```json
{"cmd":"led","on":1,"pwm":80}
{"cmd":"motor","dir":2,"pwm":40}
{"cmd":"wifi","ssid":"家里的WiFi","pass":"******"}
```

`dir`：0 停止 / 1 正转 / 2 反转；`pwm`：0~100。

状态体（`GET /api/status`，中继接口原样透传）：

```json
{"ok":1,"dev":"c3-hub","fw":"1.0.0","uptime":119,"id":"1020baadb2a0","tok":"…",
 "wifi":1,"ssid":"…","ip":"192.168.1.31","rssi":-39,
 "dht":{"ok":1,"t":27.5,"h":20.0,"age":1,"fails":0},
 "led":{"on":0,"pwm":0},"motor":{"dir":0,"pwm":0}}
```

`dht.ok=0` 时 `t/h` 为 `null`，界面必须显示 `--`。

BLE：设备名 `C3-SensorHub`，服务 `6e400001-b5a3-f393-e0a9-e50e24dcca9e`，
RX `…0002` 收 JSON，TX `…0003` 每 2 s notify（需 `requestMtu(512)` + 写 CCCD）。

## 构建

```bash
# 签名口令不放仓库：写到 local.properties（已在 .gitignore）
cat >> local.properties <<'EOF'
sdk.dir=/path/to/android-sdk
xingji.storeFile=/path/to/your.jks
xingji.storePassword=******
xingji.keyPassword=******
EOF

JAVA_HOME=/path/to/jdk17 ./gradlew assembleRelease --no-daemon
# 产物：app/build/outputs/apk/release/app-release.apk
```

没有现成签名也可以直接打 debug 包：`./gradlew assembleDebug`。

## 图标

`tools/make_icon.py` 用纯 PIL 生成（4× 超采样 + 加色辉光），不依赖 SVG/ImageMagick：

```bash
python3 tools/make_icon.py   # 重新生成全部密度图标 + 自适应图标前景/背景
```

自适应图标采用「背景层 = 渐变+光晕 / 前景层 = 图案」两层结构，图案收在安全区内。

## 目录

```
app/src/main/java/com/geektaiji/c3hub/
├── MainActivity.java   主界面 + 三通道状态机 + 配网 + 自更新
├── BleLink.java        BLE 扫描/连接/MTU/JSON 收发
├── HttpLink.java       HTTP 轮询与下发（局域网 + 中继共用）
├── HubState.java       状态解析（HTTP / BLE / 中继三种格式）
├── ApkProvider.java    手写 FileProvider，把下载好的 APK 交给系统安装器
└── UiKit.java          极简样式工具
tools/make_icon.py      图标生成器
tools/mock_device.py    假设备（宿主起 HTTP，模拟 C3 的 /api/*）
tools/capture_flow.py   无头模拟器验收流水线：安装→点按→截图→查崩溃
screenshots/            模拟器与真机验证截图
```

## 验证

```bash
python3 tools/mock_device.py 18080 > /tmp/mock.log 2>&1 &   # 假设备
python3 tools/capture_flow.py app/build/outputs/apk/release/app-release.apk screenshots
```

真机链路（ESP32-C3）实测过：配网拿到 `192.168.1.31`、温湿度实时、LED/电机下发生效、
公网中继 `online:1 / age≤2s`、手机端点击 → 设备执行 → 状态回传全链路闭环。

## 版本

| 版本 | 内容 |
|---|---|
| 1.5.0 | 更名 **万物互联**；全新科技感 IoT 图标（自适应图标）；签名口令移出仓库 |
| 1.4.0 | 新增公网远程控制（云端中继长轮询） |
| 1.3.0 | 应用内检查更新 / 自下载 / 自安装 |
| 1.2.0 | 配网热点改开放无密码，配网成功自动关闭 |
| 1.1.0 | 界面让开状态栏；连接卡精简 |
| 1.0.0 | 首版：BLE + 局域网，温湿度 / 灯 / 电机 |

## License

MIT
