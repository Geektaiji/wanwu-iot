/* 命令分发 + 设备身份（id/token） */
#include <string.h>
#include <stdio.h>
#include "app_cmd.h"
#include "app_state.h"
#include "wifi_sta.h"
#include "minijson.h"
#include "esp_log.h"
#include "esp_mac.h"
#include "esp_random.h"
#include "nvs.h"

static const char *TAG = "CMD";
static char s_id[13];
static char s_tok[17];
static bool s_ready;

static void identity_init(void)
{
    if (s_ready) return;

    uint8_t mac[6] = {0};
    esp_read_mac(mac, ESP_MAC_WIFI_STA);
    snprintf(s_id, sizeof(s_id), "%02x%02x%02x%02x%02x%02x",
             mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);

    nvs_handle_t h;
    bool ok = false;
    if (nvs_open("misc", NVS_READWRITE, &h) == ESP_OK) {
        size_t n = sizeof(s_tok);
        if (nvs_get_str(h, "tok", s_tok, &n) != ESP_OK || strlen(s_tok) != 16) {
            uint8_t r[8];
            esp_fill_random(r, sizeof(r));
            snprintf(s_tok, sizeof(s_tok), "%02x%02x%02x%02x%02x%02x%02x%02x",
                     r[0], r[1], r[2], r[3], r[4], r[5], r[6], r[7]);
            nvs_set_str(h, "tok", s_tok);
            nvs_commit(h);
            ESP_LOGW(TAG, "生成新访问 token: %s", s_tok);
        } else {
            ok = true;
        }
        nvs_close(h);
    }
    if (!ok) ESP_LOGI(TAG, "设备 id=%s token=%s", s_id, s_tok);
    s_ready = true;
}

const char *app_device_id(void)
{
    identity_init();
    return s_id;
}

const char *app_device_token(void)
{
    identity_init();
    return s_tok;
}

void app_cmd_execute(const char *json)
{
    if (!json) return;
    char cmd[16] = {0};
    if (!mjson_str(json, "cmd", cmd, sizeof(cmd))) {
        mjson_str(json, "type", cmd, sizeof(cmd));
    }
    int iv;
    bool bv;

    if (strcmp(cmd, "led") == 0) {
        bool on = g_led.on;
        int pwm = g_led.pwm;
        if (mjson_bool(json, "on", &bv))     on = bv;
        else if (mjson_int(json, "on", &iv)) on = iv != 0;
        if (mjson_int(json, "pwm", &iv))     pwm = iv;
        app_led_set(on, pwm);
        ESP_LOGI(TAG, "LED on=%d pwm=%d", g_led.on, g_led.pwm);
    } else if (strcmp(cmd, "motor") == 0) {
        int dir = g_motor.dir, pwm = g_motor.pwm;
        if (mjson_int(json, "dir", &iv)) dir = iv;
        if (mjson_int(json, "pwm", &iv)) pwm = iv;
        app_motor_set(dir, pwm);
        ESP_LOGI(TAG, "MOTOR dir=%d pwm=%d", g_motor.dir, g_motor.pwm);
    } else if (strcmp(cmd, "wifi") == 0) {
        char ssid[33] = {0}, pass[65] = {0};
        if (mjson_str(json, "ssid", ssid, sizeof(ssid)) && ssid[0]) {
            mjson_str(json, "pass", pass, sizeof(pass));
            wifi_sta_set_credentials(ssid, pass);
            ESP_LOGI(TAG, "配网: %s", ssid);
        }
    } else if (strcmp(cmd, "status") == 0) {
        /* 只回状态 */
    } else {
        ESP_LOGW(TAG, "未知命令: %s", cmd[0] ? cmd : "(空)");
    }
}
