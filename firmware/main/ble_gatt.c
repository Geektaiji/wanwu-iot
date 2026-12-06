/*
 * BLE GATT（NimBLE）—— 手机端配网 + 近场控制
 * 服务 6E400001-B5A3-F393-E0A9-E50E24DCCA9E
 *   RX 6E400002 (write)   收 JSON 命令
 *   TX 6E400003 (notify)  推状态 JSON
 * 命令格式与 HTTP 一致：{"cmd":"led","on":1,"pwm":80}
 */
#include <string.h>
#include <stdio.h>
#include "ble_gatt.h"
#include "app_state.h"
#include "wifi_sta.h"
#include "esp_log.h"
#include "app_cmd.h"
#include "minijson.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/util/util.h"
#include "services/gap/ble_svc_gap.h"
#include "services/gatt/ble_svc_gatt.h"

static const char *TAG = "BLE";
#define DEV_NAME "C3-SensorHub"

static uint8_t  s_addr_type;
static uint16_t s_conn = BLE_HS_CONN_HANDLE_NONE;
static uint16_t s_tx_handle;

static const ble_uuid128_t svc_uuid = BLE_UUID128_INIT(
    0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0,
    0x93, 0xf3, 0xa3, 0xb5, 0x01, 0x00, 0x40, 0x6e);
static const ble_uuid128_t rx_uuid = BLE_UUID128_INIT(
    0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0,
    0x93, 0xf3, 0xa3, 0xb5, 0x02, 0x00, 0x40, 0x6e);
static const ble_uuid128_t tx_uuid = BLE_UUID128_INIT(
    0x9e, 0xca, 0xdc, 0x24, 0x0e, 0xe5, 0xa9, 0xe0,
    0x93, 0xf3, 0xa3, 0xb5, 0x03, 0x00, 0x40, 0x6e);

static int status_compact(char *o, size_t n)
{
    char t[16] = "null", h[16] = "null";
    if (g_dht.ok) {
        snprintf(t, sizeof(t), "%.1f", g_dht.t);
        snprintf(h, sizeof(h), "%.1f", g_dht.h);
    }
    return snprintf(o, n,
        "{\"t\":%s,\"h\":%s,\"dhtOk\":%d,\"led\":%d,\"ledOn\":%d,"
        "\"dir\":%d,\"pwm\":%d,\"wifi\":%d,\"ip\":\"%s\",\"ssid\":\"%s\",\"rssi\":%d,"
        "\"id\":\"%s\",\"tok\":\"%s\"}",
        t, h, g_dht.ok, g_led.pwm, g_led.on,
        g_motor.dir, g_motor.pwm, g_wifi.connected, g_wifi.ip, g_wifi.ssid, g_wifi.rssi,
        app_device_id(), app_device_token());
}

static void notify_status(void)
{
    if (s_conn == BLE_HS_CONN_HANDLE_NONE || !s_tx_handle) return;
    char js[320];
    int n = status_compact(js, sizeof(js));
    struct os_mbuf *om = ble_hs_mbuf_from_flat(js, n);
    if (!om) return;
    int rc = ble_gatts_notify_custom(s_conn, s_tx_handle, om);
    if (rc != 0 && rc != BLE_HS_ENOTCONN && rc != BLE_HS_EDISABLED) {
        ESP_LOGW(TAG, "notify rc=%d", rc);
    }
}

static void handle_cmd(const char *js)
{
    app_cmd_execute(js);      /* 统一走 app_cmd，BLE/HTTP/云端行为一致 */
    notify_status();
}

static int gatt_access(uint16_t conn, uint16_t attr,
                       struct ble_gatt_access_ctxt *ctxt, void *arg)
{
    if (ctxt->op == BLE_GATT_ACCESS_OP_WRITE_CHR) {
        uint16_t len = OS_MBUF_PKTLEN(ctxt->om);
        char buf[384];
        if (len >= sizeof(buf)) len = sizeof(buf) - 1;
        uint16_t out = 0;
        if (ble_hs_mbuf_to_flat(ctxt->om, buf, len, &out) != 0) return BLE_ATT_ERR_UNLIKELY;
        buf[out] = 0;
        handle_cmd(buf);
        return 0;
    }
    if (ctxt->op == BLE_GATT_ACCESS_OP_READ_CHR) {
        char js[320];
        int n = status_compact(js, sizeof(js));
        if (os_mbuf_append(ctxt->om, js, n) != 0) return BLE_ATT_ERR_INSUFFICIENT_RES;
        return 0;
    }
    return BLE_ATT_ERR_UNLIKELY;
}

static const struct ble_gatt_chr_def chars[] = {
    {
        .uuid       = &rx_uuid.u,
        .access_cb  = gatt_access,
        .flags      = BLE_GATT_CHR_F_WRITE | BLE_GATT_CHR_F_WRITE_NO_RSP,
    },
    {
        .uuid       = &tx_uuid.u,
        .access_cb  = gatt_access,
        .flags      = BLE_GATT_CHR_F_NOTIFY | BLE_GATT_CHR_F_READ,
    },
    { 0 }
};

static const struct ble_gatt_svc_def svcs[] = {
    {
        .type            = BLE_GATT_SVC_TYPE_PRIMARY,
        .uuid            = &svc_uuid.u,
        .characteristics = chars,
    },
    { 0 }
};

static int gap_event(struct ble_gap_event *ev, void *arg);

static void adv_start(void)
{
    struct ble_hs_adv_fields f;
    memset(&f, 0, sizeof(f));
    const char *name = ble_svc_gap_device_name();
    f.name = (const uint8_t *)name;
    f.name_len = strlen(name);
    f.name_is_complete = 1;
    int rc = ble_gap_adv_set_fields(&f);
    if (rc != 0) {
        ESP_LOGE(TAG, "adv_set_fields rc=%d", rc);
        return;
    }

    struct ble_gap_adv_params p;
    memset(&p, 0, sizeof(p));
    p.conn_mode  = BLE_GAP_CONN_MODE_UND;
    p.disc_mode  = BLE_GAP_DISC_MODE_GEN;
    p.itvl_min   = 0x20;                   /* 20ms */
    p.itvl_max   = 0x30;                   /* 30ms */
    p.channel_map = 7;                     /* 37/38/39 全用 */
    rc = ble_gap_adv_start(s_addr_type, NULL, BLE_HS_FOREVER, &p, gap_event, NULL);
    if (rc != 0 && rc != BLE_HS_EALREADY) {
        ESP_LOGE(TAG, "adv_start rc=%d", rc);
    } else {
        ESP_LOGI(TAG, "广播中: %s", DEV_NAME);
    }
}

static int gap_event(struct ble_gap_event *ev, void *arg)
{
    switch (ev->type) {
    case BLE_GAP_EVENT_CONNECT:
        if (ev->connect.status == 0) {
            s_conn = ev->connect.conn_handle;
            ESP_LOGI(TAG, "手机已连接 conn=%d", s_conn);
            ble_gattc_exchange_mtu(s_conn, NULL, NULL);
            notify_status();
        } else {
            adv_start();
        }
        return 0;

    case BLE_GAP_EVENT_DISCONNECT:
        ESP_LOGW(TAG, "断开 reason=%d", ev->disconnect.reason);
        s_conn = BLE_HS_CONN_HANDLE_NONE;
        adv_start();
        return 0;

    case BLE_GAP_EVENT_ADV_COMPLETE:
        adv_start();
        return 0;

    case BLE_GAP_EVENT_SUBSCRIBE:
        if (ev->subscribe.attr_handle == s_tx_handle) {
            ESP_LOGI(TAG, "notify 已订阅: %d", ev->subscribe.cur_notify);
        }
        return 0;

    case BLE_GAP_EVENT_MTU:
        ESP_LOGI(TAG, "MTU = %d", ev->mtu.value);
        return 0;

    default:
        return 0;
    }
}

static void on_sync(void)
{
    ble_hs_util_ensure_addr(0);
    ble_hs_id_infer_auto(0, &s_addr_type);
    uint8_t a[6] = {0};
    ble_hs_id_copy_addr(s_addr_type, a, NULL);
    ESP_LOGI(TAG, "广播地址类型=%d  MAC=%02X:%02X:%02X:%02X:%02X:%02X",
             s_addr_type, a[0], a[1], a[2], a[3], a[4], a[5]);
    if (ble_gatts_find_chr(&svc_uuid.u, &tx_uuid.u, NULL, &s_tx_handle) != 0) {
        ESP_LOGE(TAG, "找不到 TX 特征，notify 不可用");
    }
    adv_start();
}

static void on_reset(int reason)
{
    ESP_LOGW(TAG, "host reset, reason=%d", reason);
}

static void host_task(void *param)
{
    nimble_port_run();
    nimble_port_freertos_deinit();
}

#ifdef HUB_BLE_SCAN_TEST
static int disc_event(struct ble_gap_event *ev, void *arg);

static void ble_scan_task(void *arg)
{
    vTaskDelay(pdMS_TO_TICKS(3000));
    struct ble_gap_disc_params dp;
    memset(&dp, 0, sizeof(dp));
    dp.itvl = 0x50;
    dp.window = 0x40;
    int rc = ble_gap_disc(s_addr_type, 10000, &dp, disc_event, NULL);
    ESP_LOGI(TAG, "自检扫描开始 rc=%d", rc);
    vTaskDelay(pdMS_TO_TICKS(11000));
    ESP_LOGI(TAG, "自检扫描结束");
    vTaskDelete(NULL);
}

static int disc_event(struct ble_gap_event *ev, void *arg)
{
    if (ev->type == BLE_GAP_EVENT_DISC) {
        uint8_t *a = ev->disc.addr.val;
        ESP_LOGI(TAG, "自检发现 %02X:%02X:%02X:%02X:%02X:%02X rssi=%d evtype=%d",
                 a[5], a[4], a[3], a[2], a[1], a[0],
                 ev->disc.rssi, ev->disc.event_type);
    } else if (ev->type == BLE_GAP_EVENT_DISC_COMPLETE) {
        ESP_LOGI(TAG, "自检扫描完成 reason=%d", ev->disc_complete.reason);
    }
    return 0;
}
#endif

static void notify_task(void *arg)
{
    while (1) {
        vTaskDelay(pdMS_TO_TICKS(2000));
        notify_status();
    }
}

esp_err_t ble_gatt_start(void)
{
    esp_err_t err = nimble_port_init();
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "nimble_port_init: %s", esp_err_to_name(err));
        return err;
    }

    ble_hs_cfg.sync_cb  = on_sync;
    ble_hs_cfg.reset_cb = on_reset;

    ble_svc_gap_init();
    ble_svc_gatt_init();
    if (ble_gatts_count_cfg(svcs) != 0 || ble_gatts_add_svcs(svcs) != 0) {
        ESP_LOGE(TAG, "GATT 服务注册失败");
        return ESP_FAIL;
    }
    ble_svc_gap_device_name_set(DEV_NAME);

    nimble_port_freertos_init(host_task);
    xTaskCreate(notify_task, "ble_ntf", 4096, NULL, 4, NULL);
#ifdef HUB_BLE_SCAN_TEST
    xTaskCreate(ble_scan_task, "ble_scan", 4096, NULL, 4, NULL);
#endif
    ESP_LOGI(TAG, "BLE 启动，设备名 %s", DEV_NAME);
    return ESP_OK;
}
