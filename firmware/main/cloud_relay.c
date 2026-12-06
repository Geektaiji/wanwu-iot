/*
 * 云端中继客户端 —— 让手机在任何网络下都能控制设备
 *
 * 家里没有公网 IP，所以设备主动出站：
 *   1. 每 2s POST 状态到 /c3relay/dev/<id>/status
 *   2. 长轮询 GET /c3relay/dev/<id>/cmd?wait=15 取命令，拿到就执行
 * 手机访问 /c3relay/app/<id>/... ，两条都是出站连接，天然穿 NAT。
 *
 * 注意：TLS 握手在 C3 上要 2~5s，每次都新建连接会把空闲任务饿到触发任务看门狗，
 * 所以这里保持 keep-alive、复用同一个 client，只在出错时重建。
 */
#include <string.h>
#include <stdio.h>
#include "cloud_relay.h"
#include "app_state.h"
#include "app_cmd.h"
#include "esp_http_client.h"
#include "esp_crt_bundle.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

static const char *TAG = "CLOUD";
#define BASE "https://dl.8-138-252-227.sslip.io/c3relay"

typedef struct {
    char  *buf;
    size_t cap;
    size_t len;
} capture_t;

static esp_err_t on_data(esp_http_client_event_t *e)
{
    capture_t *c = (capture_t *)e->user_data;
    if (e->event_id == HTTP_EVENT_ON_DATA && c && c->buf) {
        size_t n = (size_t)e->data_len;
        if (c->len + n + 1 < c->cap) {
            memcpy(c->buf + c->len, e->data, n);
            c->len += n;
            c->buf[c->len] = 0;
        }
    }
    return ESP_OK;
}

static esp_http_client_handle_t make_client(capture_t *cap, int timeout_ms, bool post)
{
    esp_http_client_config_t cfg = {
        .url               = BASE "/healthy",   /* 必须有初始 URL，之后用 set_url 换 */
        .crt_bundle_attach = esp_crt_bundle_attach,
        .timeout_ms        = timeout_ms,
        .keep_alive_enable = true,
        .buffer_size       = 1024,
        .buffer_size_tx    = 512,
        .event_handler     = on_data,
        .user_data         = cap,
        .method            = post ? HTTP_METHOD_POST : HTTP_METHOD_GET,
    };
    return esp_http_client_init(&cfg);
}

/* ---------------- 状态上报 ---------------- */
static char s_st_body[512];
static capture_t s_st_cap = { .buf = NULL, .cap = 0, .len = 0 };
static esp_http_client_handle_t s_st_cli;

static void post_status(void)
{
    char url[200];
    snprintf(url, sizeof(url), BASE "/dev/%s/status?tok=%s",
             app_device_id(), app_device_token());

    for (int attempt = 0; attempt < 2; attempt++) {
        if (!s_st_cli) {
            s_st_cli = make_client(&s_st_cap, 10000, true);
            if (!s_st_cli) {
                ESP_LOGE(TAG, "http_client_init 失败（内存不足？）");
                return;
            }
        }
        app_status_json(s_st_body, sizeof(s_st_body));
        esp_http_client_set_url(s_st_cli, url);
        esp_http_client_set_header(s_st_cli, "Content-Type", "application/json");
        esp_http_client_set_post_field(s_st_cli, s_st_body, strlen(s_st_body));

        esp_err_t err = esp_http_client_perform(s_st_cli);
        int code = esp_http_client_get_status_code(s_st_cli);
        if (err == ESP_OK && code == 200) {
            return;
        }
        ESP_LOGW(TAG, "上报失败 err=%s http=%d%s", esp_err_to_name(err), code,
                 attempt == 0 ? "，重建连接重试" : "");
        esp_http_client_cleanup(s_st_cli);
        s_st_cli = NULL;
        vTaskDelay(pdMS_TO_TICKS(500));
    }
}

static void status_task(void *arg)
{
    vTaskDelay(pdMS_TO_TICKS(2500));
    int n = 0;
    while (1) {
        if (g_wifi.connected) {
            post_status();
            if ((n++ % 30) == 0) ESP_LOGI(TAG, "状态已上报（约第 %d 次）", n);
        }
        vTaskDelay(pdMS_TO_TICKS(2000));
    }
}

/* ---------------- 命令长轮询 ---------------- */
static char s_cmd_resp[512];
static capture_t s_cmd_cap = { .buf = s_cmd_resp, .cap = sizeof(s_cmd_resp), .len = 0 };
static esp_http_client_handle_t s_cmd_cli;

static void cmd_task(void *arg)
{
    char url[220];
    vTaskDelay(pdMS_TO_TICKS(3500));
    while (1) {
        if (!g_wifi.connected) {
            vTaskDelay(pdMS_TO_TICKS(2000));
            continue;
        }
        if (!s_cmd_cli) {
            s_cmd_cli = make_client(&s_cmd_cap, 25000, false);
            if (!s_cmd_cli) {
                vTaskDelay(pdMS_TO_TICKS(3000));
                continue;
            }
        }
        snprintf(url, sizeof(url), BASE "/dev/%s/cmd?tok=%s&wait=15",
                 app_device_id(), app_device_token());
        s_cmd_cap.len = 0;
        if (s_cmd_cap.cap) s_cmd_resp[0] = 0;

        esp_http_client_set_url(s_cmd_cli, url);
        esp_err_t err = esp_http_client_perform(s_cmd_cli);
        int code = esp_http_client_get_status_code(s_cmd_cli);

        if (err != ESP_OK) {
            ESP_LOGW(TAG, "轮询出错: %s，重建连接", esp_err_to_name(err));
            esp_http_client_cleanup(s_cmd_cli);
            s_cmd_cli = NULL;
            vTaskDelay(pdMS_TO_TICKS(3000));
            continue;
        }
        if (code == 200 && s_cmd_cap.len) {
            ESP_LOGI(TAG, "收到云端命令: %s", s_cmd_resp);
            app_cmd_execute(s_cmd_resp);
            post_status();               /* 立刻回报，手机不用等下一轮 */
        }
        vTaskDelay(pdMS_TO_TICKS(100));  /* 防空转打满 CPU0 */
    }
}

esp_err_t cloud_relay_start(void)
{
    ESP_LOGI(TAG, "云端中继已启动  id=%s", app_device_id());
    xTaskCreate(status_task, "cl_stat", 6144, NULL, 3, NULL);
    xTaskCreate(cmd_task, "cl_cmd", 6144, NULL, 3, NULL);
    return ESP_OK;
}
