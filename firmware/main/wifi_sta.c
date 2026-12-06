/* WiFi STA：凭据存 NVS，断线自动重连，支持扫描 */
#include <string.h>
#include <stdio.h>
#include "wifi_sta.h"
#include "app_state.h"
#include "esp_wifi.h"
#include "esp_netif.h"
#include "esp_event.h"
#include "esp_log.h"
#include "nvs.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

static const char *TAG = "WIFI";
#define NVS_NS "wifi"

static esp_netif_t *s_netif;
static bool s_started;
static bool s_have_creds;
static volatile bool s_want_ap = true;   /* 配网热点：未配网时开，配完关 */

#define AP_SSID "C3-SensorHub"

static void load_creds(char *ssid, size_t sn, char *pass, size_t pn)
{
    nvs_handle_t h;
    ssid[0] = 0;
    pass[0] = 0;
    if (nvs_open(NVS_NS, NVS_READONLY, &h) != ESP_OK) return;
    size_t l = sn;
    nvs_get_str(h, "ssid", ssid, &l);
    l = pn;
    nvs_get_str(h, "pass", pass, &l);
    nvs_close(h);
}

static void update_ip(void)
{
    esp_netif_ip_info_t ip;
    if (s_netif && esp_netif_get_ip_info(s_netif, &ip) == ESP_OK && ip.ip.addr) {
        snprintf(g_wifi.ip, sizeof(g_wifi.ip), IPSTR, IP2STR(&ip.ip));
    } else {
        strcpy(g_wifi.ip, "0.0.0.0");
    }
}

static void update_rssi(void)
{
    wifi_ap_record_t ap;
    if (esp_wifi_sta_get_ap_info(&ap) == ESP_OK) {
        g_wifi.rssi = ap.rssi;
    }
}

static void event_handler(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    if (base == WIFI_EVENT) {
        if (id == WIFI_EVENT_STA_START) {
            if (s_have_creds) esp_wifi_connect();
        } else if (id == WIFI_EVENT_STA_CONNECTED) {
            g_wifi.connected = true;
            ESP_LOGI(TAG, "已连上 AP: %s", g_wifi.ssid);
        } else if (id == WIFI_EVENT_STA_DISCONNECTED) {
            wifi_event_sta_disconnected_t *d = (wifi_event_sta_disconnected_t *)data;
            g_wifi.connected = false;
            g_wifi.rssi = 0;
            strcpy(g_wifi.ip, "0.0.0.0");
            g_wifi.retries++;
            ESP_LOGW(TAG, "断开 (reason %d)，第 %d 次重连", d->reason, g_wifi.retries);
            /* 密码错/找不到 AP：把配网热点重新打开，方便手机改配置 */
            if (d->reason == 15 || d->reason == 201 || d->reason == 205 ||
                d->reason == 2 || d->reason == 3) {
                s_want_ap = true;
            }
            if (s_have_creds) {
                /* 凭据错(15/205)就先别疯连，5s 后再说 */
                vTaskDelay(pdMS_TO_TICKS(d->reason == 15 || d->reason == 205 ? 5000 : 500));
                esp_wifi_connect();
            }
        }
    } else if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) {
        ip_event_got_ip_t *e = (ip_event_got_ip_t *)data;
        snprintf(g_wifi.ip, sizeof(g_wifi.ip), IPSTR, IP2STR(&e->ip_info.ip));
        g_wifi.connected = true;
        g_wifi.retries = 0;
        update_rssi();
        s_want_ap = false;                 /* 配网成功：热点收掉 */
        ESP_LOGI(TAG, "拿到 IP: %s  RSSI=%d", g_wifi.ip, g_wifi.rssi);
    }
}

/* 按需开关配网热点（切换 APSTA/STA 模式） */
static void ap_switch_task(void *arg)
{
    while (1) {
        bool want = s_want_ap;
        if (want != g_wifi.ap_on) {
            esp_err_t err = esp_wifi_set_mode(want ? WIFI_MODE_APSTA : WIFI_MODE_STA);
            if (err == ESP_OK) {
                g_wifi.ap_on = want;
                if (want) {
                    ESP_LOGW(TAG, "配网热点已开启（无密码）http://192.168.4.1");
                } else {
                    ESP_LOGI(TAG, "配网完成，热点已关闭");
                }
            } else {
                ESP_LOGE(TAG, "切换 AP 模式失败: %s", esp_err_to_name(err));
            }
        }
        vTaskDelay(pdMS_TO_TICKS(500));
    }
}

esp_err_t wifi_sta_start(void)
{
    if (s_started) return ESP_OK;

    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    s_netif = esp_netif_create_default_wifi_sta();

    wifi_init_config_t cfg = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&cfg));
    ESP_ERROR_CHECK(esp_event_handler_instance_register(WIFI_EVENT, ESP_EVENT_ANY_ID,
                                                        event_handler, NULL, NULL));
    ESP_ERROR_CHECK(esp_event_handler_instance_register(IP_EVENT, IP_EVENT_STA_GOT_IP,
                                                        event_handler, NULL, NULL));

    char ssid[33], pass[65];
    load_creds(ssid, sizeof(ssid), pass, sizeof(pass));
    s_have_creds = ssid[0] != 0;

    wifi_config_t wc = {0};
    strncpy((char *)wc.sta.ssid, ssid, sizeof(wc.sta.ssid) - 1);
    strncpy((char *)wc.sta.password, pass, sizeof(wc.sta.password) - 1);
    wc.sta.threshold.authmode = ssid[0] ? WIFI_AUTH_WPA2_PSK : WIFI_AUTH_OPEN;
    if (strlen(pass) == 0) wc.sta.threshold.authmode = WIFI_AUTH_OPEN;

    /* 设备热点：没有路由器时手机直连设备也能控制。
     * 规则（配网用）：没配网 = 开放热点（无密码）；配网成功拿到 IP = 关掉热点 */
    esp_netif_create_default_wifi_ap();
    wifi_config_t ac = {0};
    strncpy((char *)ac.ap.ssid, AP_SSID, sizeof(ac.ap.ssid) - 1);
    ac.ap.ssid_len = strlen(AP_SSID);
    ac.ap.channel = 6;
    ac.ap.max_connection = 3;
    ac.ap.authmode = WIFI_AUTH_OPEN;      /* 配网热点不设密码 */
    ac.ap.password[0] = 0;

    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_APSTA));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_STA, &wc));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_AP, &ac));
    ESP_ERROR_CHECK(esp_wifi_set_ps(WIFI_PS_NONE));   /* 关了省电，响应快、RSSI 稳 */
    ESP_ERROR_CHECK(esp_wifi_start());

    strncpy(g_wifi.ssid, ssid, sizeof(g_wifi.ssid) - 1);
    strcpy(g_wifi.ip, "0.0.0.0");
    g_wifi.connected = false;
    g_wifi.ap_on = true;
    strncpy(g_wifi.ap_ssid, AP_SSID, sizeof(g_wifi.ap_ssid) - 1);
    strcpy(g_wifi.ap_ip, "192.168.4.1");
    s_started = true;

    ESP_LOGI(TAG, "配网热点: %s（无密码）  http://192.168.4.1", AP_SSID);

    xTaskCreate(ap_switch_task, "ap_sw", 3072, NULL, 3, NULL);

    if (!ssid[0]) {
        ESP_LOGW(TAG, "NVS 里没有 WiFi 凭据，等 BLE/HTTP 配网");
    } else {
        ESP_LOGI(TAG, "用已存凭据连接: %s", ssid);
    }
    return ESP_OK;
}

bool wifi_sta_has_credentials(char *ssid, size_t n)
{
    char p[65];
    load_creds(ssid, n, p, sizeof(p));
    return ssid[0] != 0;
}

/* 清掉配网信息并重新开放配网热点（长按 BOOT 键触发） */
void wifi_sta_clear_credentials(void)
{
    nvs_handle_t h;
    if (nvs_open(NVS_NS, NVS_READWRITE, &h) == ESP_OK) {
        nvs_erase_all(h);
        nvs_commit(h);
        nvs_close(h);
    }
    s_have_creds = false;
    g_wifi.ssid[0] = 0;
    strcpy(g_wifi.ip, "0.0.0.0");
    g_wifi.connected = false;
    s_want_ap = true;
    esp_wifi_disconnect();
    ESP_LOGW(TAG, "配网信息已清除，重新开放配网热点");
}

esp_err_t wifi_sta_set_credentials(const char *ssid, const char *pass)
{
    if (!ssid || !ssid[0]) return ESP_ERR_INVALID_ARG;

    nvs_handle_t h;
    esp_err_t err = nvs_open(NVS_NS, NVS_READWRITE, &h);
    if (err != ESP_OK) return err;
    nvs_set_str(h, "ssid", ssid);
    nvs_set_str(h, "pass", pass ? pass : "");
    err = nvs_commit(h);
    nvs_close(h);
    if (err != ESP_OK) return err;

    strncpy(g_wifi.ssid, ssid, sizeof(g_wifi.ssid) - 1);
    s_have_creds = true;
    ESP_LOGI(TAG, "保存新凭据并重连: %s", ssid);

    wifi_config_t wc = {0};
    strncpy((char *)wc.sta.ssid, ssid, sizeof(wc.sta.ssid) - 1);
    strncpy((char *)wc.sta.password, pass ? pass : "", sizeof(wc.sta.password) - 1);
    wc.sta.threshold.authmode = (pass && pass[0]) ? WIFI_AUTH_WPA2_PSK : WIFI_AUTH_OPEN;
    esp_wifi_disconnect();
    esp_wifi_set_config(WIFI_IF_STA, &wc);
    vTaskDelay(pdMS_TO_TICKS(200));
    esp_wifi_connect();
    return ESP_OK;
}

int wifi_sta_scan_json(char *out, size_t n)
{
    wifi_scan_config_t sc = { .show_hidden = 0 };
    esp_err_t err = esp_wifi_scan_start(&sc, true);
    if (err != ESP_OK) {
        return snprintf(out, n, "{\"ok\":0,\"err\":\"%s\"}", esp_err_to_name(err));
    }
    uint16_t num = 20;
    static wifi_ap_record_t recs[20];
    if (esp_wifi_scan_get_ap_records(&num, recs) != ESP_OK) num = 0;

    int len = snprintf(out, n, "{\"ok\":1,\"nets\":[");
    for (int i = 0; i < num && len < (int)n - 80; i++) {
        len += snprintf(out + len, n - len,
                        "%s{\"ssid\":\"%.32s\",\"rssi\":%d,\"auth\":%d}",
                        i ? "," : "", (char *)recs[i].ssid, recs[i].rssi, recs[i].authmode);
    }
    len += snprintf(out + len, n - len, "]}");
    return len;
}
