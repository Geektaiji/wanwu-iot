# 万物互联 · WanWu IoT

一套**完整可跑**的自托管物联网控制闭环：ESP32-C3 设备固件 + 安卓 App + 公网中继服务端。
手机在**任何网络**（同一 WiFi、蓝牙近场、甚至 4G）下都能看温湿度、控灯、控电机。

```
wanwu-iot/
├── firmware/   ESP32-C3 SuperMini 固件（ESP-IDF v6）：DHT11 / LED / L9110H / BLE / HTTP / 中继客户端
├── android/    安卓 App「万物互联」：纯 framework Java，零第三方依赖，300 多 KB
├── relay/      公网中继（Python 标准库，systemd + Caddy 反代），让没有公网 IP 的家也能被控
└── docs/       图标与截图（android/docs）
```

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
中继只存内存状态（在线窗口 15 秒），不落盘、不碰用户数据。

## 三通道对比

| 通道 | 前提 | 延迟 | 用途 |
|---|---|---|---|
| BLE | 手机在设备 10 米内 | < 100 ms | 首次配网、近场调试 |
| 局域网 | 手机和设备在同一 WiFi | ~2 s 轮询 | 家里日常使用 |
| 公网中继 | 设备能上外网 | ~2 s（长轮询） | 人在外面 |

## 快速开始

### 1. 固件（device）

```bash
cd firmware
. $IDF_PATH/export.sh          # ESP-IDF v6.x
idf.py set-target esp32c3
idf.py -p /dev/ttyACM0 flash monitor
```

- 空片直接能跑：未配网时开**开放热点** `C3-SensorHub`（无密码），手机连上后打开 `http://192.168.4.1` 即可控制并配网
- 配网成功（拿到 IP）后热点自动关闭；掉线会自动重开，方便改错密码
- 长按 BOOT(GPIO9) 3 秒 = 清除配网
- 接线：DHT11 DATA→GPIO5（10K 上拉 3.3V）、LED→GPIO8（低有效）、L9110H IA→GPIO6 / IB→GPIO7
- 电机电源必须外部 2.5~12V 并与板子共地，板载 LDO 只有 500mA 带不动电机

> 原生 USB-Serial/JTAG 板：打开串口时若 DTR/RTS 为高，芯片会停在下载模式。脚本里 open 后立刻把 `dtr=False, rts=False`。

### 2. App（android）

```bash
cd android
cat >> local.properties <<'EOF'
sdk.dir=/path/to/android-sdk
xingji.storeFile=/path/to/your.jks
xingji.storePassword=******
xingji.keyPassword=******
EOF
JAVA_HOME=/path/to/jdk17 ./gradlew assembleRelease --no-daemon
# 产物 android/app/build/outputs/apk/release/app-release.apk
```

详细功能、协议、目录说明见 [android/README.md](android/README.md)。

### 3. 中继（relay）

```bash
# 部署到有公网 IP 的机器
scp relay/relay.py root@<vps>:/opt/c3relay/relay.py
scp relay/c3relay.service root@<vps>:/etc/systemd/system/
ssh root@<vps> 'systemctl enable --now c3relay'      # 监听 127.0.0.1:8123

# Caddy 反代（保留 /c3relay 前缀，relay.py 自己会剥）
#   handle /c3relay/* { reverse_proxy 127.0.0.1:8123 }
#   @private not path /c3relay/*
```

固件里的 `main/cloud_relay.c` 把 `BASE` 改成你的域名即可。App 里的 `CLOUD_BASE` 同理。

## 协议

命令体在三种通道上完全一致：

```json
{"cmd":"led","on":1,"pwm":80}
{"cmd":"motor","dir":2,"pwm":40}
{"cmd":"wifi","ssid":"家里的WiFi","pass":"******"}
```

`dir`：0 停止 / 1 正转 / 2 反转；`pwm`：0~100。

状态体（`GET /api/status`）：

```json
{"ok":1,"dev":"c3-hub","fw":"1.0.0","uptime":119,"id":"1020baadb2a0","tok":"…",
 "wifi":1,"ssid":"…","ip":"192.168.1.31","rssi":-39,
 "dht":{"ok":1,"t":27.5,"h":20.0,"age":1,"fails":0},
 "led":{"on":0,"pwm":0},"motor":{"dir":0,"pwm":0}}
```

`dht.ok=0` 时 `t/h` 为 `null`，界面显示 `--`，绝不编造读数。

中继接口：

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/c3relay/dev/<id>/status?tok=` | 设备上报状态（每 2s） |
| GET | `/c3relay/dev/<id>/cmd?tok=&wait=15` | 设备长轮询取命令，204 = 无命令 |
| GET | `/c3relay/app/<id>/status?tok=` | App 查询：`{ok,online,age,status}` |
| POST | `/c3relay/app/<id>/cmd?tok=` | App 下发：`{ok,queued}` |

设备身份：`id` = MAC 十二位十六进制；`tok` = 首次开机随机生成存 NVS。
App 第一次通过 BLE 或局域网连上设备时自动学会并存本地。

## 自托管清单

| 部件 | 依赖 |
|---|---|
| 固件 | ESP-IDF v6.x（无第三方组件，JSON 用自带的 `minijson.c`） |
| App | JDK 17 + Android SDK 35（无 AndroidX / OkHttp / Kotlin） |
| 中继 | Python 3.8+ 标准库（无 pip 依赖） |
| 反代 | Caddy（自动 HTTPS） |

## 版本

| 版本 | 内容 |
|---|---|
| 1.6.3 | 温度/湿度单位并入同一控件（数字独占宽度）、数值与按钮自适应字号，大字体下不再挤成一位 |
| 1.6.2 | 大字号适配：数值 autoSize、按钮文案收短 |
| 1.6.1 | 修：点 [BLE 连接] 两秒后自动跳去局域网（不同网段时表现为"蓝牙读数不对"） |
| 1.6.0 | 电机停止保留设定百分比；温湿度超 DHT11 量程给提示；固件打印原始帧 |
| 1.5.0 | 更名 **万物互联**；科技感 IoT 自适应图标；签名口令移出仓库；仓库合并为 monorepo |
| 1.4.0 | 公网远程控制（云端中继长轮询） |
| 1.3.0 | 应用内检查更新 / 自下载 / 自安装 |
| 1.2.0 | 配网热点改开放无密码，配网成功自动关闭 |
| 1.1.0 | 界面让开状态栏；连接卡精简 |
| 1.0.0 | 首版：BLE + 局域网，温湿度 / 灯 / 电机 |

## License

MIT
