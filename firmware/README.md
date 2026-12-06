# 固件（ESP32-C3 SuperMini）

ESP-IDF v6 工程，无第三方组件（JSON 用自带 `minijson.c`，不用 cJSON）。

## 编译烧写

```bash
. $IDF_PATH/export.sh
idf.py set-target esp32c3     # 首次
idf.py build
idf.py -p /dev/ttyACM0 flash monitor
```

## 引脚

| 功能 | 引脚 | 备注 |
|---|---|---|
| DHT11 DATA | GPIO5 | 需 10K 上拉到 3.3V |
| 板载蓝灯 | GPIO8 | **低电平点亮**（LEDC invert），PWM 5kHz |
| L9110H IA | GPIO6 | 正转，PWM 1kHz（按手册降频，5kHz 会热） |
| L9110H IB | GPIO7 | 反转 |
| BOOT | GPIO9 | 长按 3 秒清配网 + 重开热点 |

USB 走芯片内置 USB-Serial/JTAG（GPIO18/19），不需要 CH340。

## 源码结构

```
main/
├── main.c          初始化、状态 JSON、LED/电机 PWM
├── dht11.c         RMT 硬件捕获（不关中断，WiFi+BLE 共存不丢时序）
├── wifi_sta.c      STA + 开放 SoftAP 配网，拿到 IP 自动关热点
├── http_api.c      /api/status · /api/scan · POST /api/{led,motor,wifi} + 内嵌网页
├── ble_gatt.c      NimBLE GATT（6e400001…，RX 收命令 / TX 2s notify）
├── cloud_relay.c   公网中继客户端：状态上报 + 命令长轮询
├── app_cmd.c       统一命令分发 + 设备 id/token（NVS）
└── minijson.c      极简扁平 JSON 取值
```

## 坑

- **DTR/RTS 陷阱**：打开 `/dev/ttyACM0` 会把芯片按进下载模式 → open 后立刻 `dtr=False; rts=False`
- **TLS 握手慢**：C3 上 2~7 秒，必须 keep-alive 复用 client，并把 `CONFIG_ESP_TASK_WDT_TIMEOUT_S` 提到 30，否则任务看门狗误报
- **`esp_http_client_init()` 必须给初始 URL**，之后才能 `set_url()` 换地址
- 长轮询收到 204 后要 `vTaskDelay`，否则空转打满 CPU0
- IDF v6 已移除 cJSON 组件，别写 `REQUIRES json`

## 云端

`main/cloud_relay.c` 里 `#define BASE "https://你的域名/c3relay"`，配合仓库 `relay/` 一起用。
