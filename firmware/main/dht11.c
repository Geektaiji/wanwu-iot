/*
 * DHT11 单总线读取 —— 用 RMT 硬件捕获，4ms 数据期间不关中断（WiFi/BLE 共存时更稳）
 * 时序：主机拉低 >=18ms → 释放 → 从机 80us 低 + 80us 高 → 40 bit
 *       每 bit = 50us 低 + (26~28us 高 = 0 / 70us 高 = 1)
 */
#include <string.h>
#include "dht11.h"
#include "driver/rmt_rx.h"
#include "driver/gpio.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"

#define RMT_RES_HZ   1000000      /* 1 tick = 1us */
#define MAX_SYMS     48
#define MAX_EDGES    96

static const char *TAG = "DHT11";

static rmt_channel_handle_t s_rx;
static rmt_symbol_word_t    s_syms[MAX_SYMS];
static volatile size_t      s_num;
static volatile TaskHandle_t s_wait_task;
static int                  s_pin = -1;

static bool rx_done_cb(rmt_channel_handle_t ch, const rmt_rx_done_event_data_t *edata, void *ud)
{
    s_num = edata->num_symbols;
    BaseType_t hp = pdFALSE;
    if (s_wait_task) {
        vTaskNotifyGiveFromISR(s_wait_task, &hp);
    }
    return hp == pdTRUE;
}

esp_err_t dht11_init(int gpio_num)
{
    s_pin = gpio_num;
    gpio_config_t io = {
        .pin_bit_mask = 1ULL << gpio_num,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    esp_err_t err = gpio_config(&io);
    if (err != ESP_OK) return err;

    rmt_rx_channel_config_t c = {
        .clk_src           = RMT_CLK_SRC_DEFAULT,
        .resolution_hz     = RMT_RES_HZ,
        .mem_block_symbols = MAX_SYMS,
        .gpio_num          = gpio_num,
        .flags.with_dma    = 0,
        .flags.invert_in   = 0,
        .flags.allow_pd    = 0,
    };
    err = rmt_new_rx_channel(&c, &s_rx);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "rmt_new_rx_channel: %s", esp_err_to_name(err));
        return err;
    }
    rmt_rx_event_callbacks_t cbs = { .on_recv_done = rx_done_cb };
    err = rmt_rx_register_event_callbacks(s_rx, &cbs, NULL);
    if (err != ESP_OK) return err;
    return rmt_enable(s_rx);
}

/* 把 symbol 展平成 (电平, 微秒) 序列 */
static int flatten(uint16_t *lvl, uint32_t *dur, int max)
{
    int n = 0;
    for (size_t i = 0; i < s_num && i < MAX_SYMS; i++) {
        if (s_syms[i].duration0 && n < max) {
            lvl[n] = s_syms[i].level0;
            dur[n] = s_syms[i].duration0;
            n++;
        }
        if (s_syms[i].duration1 && n < max) {
            lvl[n] = s_syms[i].level1;
            dur[n] = s_syms[i].duration1;
            n++;
        }
    }
    return n;
}

esp_err_t dht11_read(dht11_sample_t *out)
{
    if (s_pin < 0 || !out) return ESP_ERR_INVALID_STATE;

    s_wait_task = xTaskGetCurrentTaskHandle();
    s_num = 0;
    ulTaskNotifyTake(pdTRUE, 0);          /* 清掉残留通知 */

    /* 1. 主机起始信号：拉低 20ms */
    gpio_set_level(s_pin, 0);
    gpio_set_direction(s_pin, GPIO_MODE_OUTPUT);
    vTaskDelay(pdMS_TO_TICKS(20));

    /* 2. 先武装接收，再释放总线，避免错过响应头 */
    rmt_receive_config_t rc = {
        .signal_range_min_ns = 1000,          /* 滤掉 <1us 毛刺 */
        .signal_range_max_ns = 25 * 1000 * 1000,
    };
    esp_err_t err = rmt_receive(s_rx, s_syms, sizeof(s_syms), &rc);
    if (err != ESP_OK) return err;

    gpio_set_direction(s_pin, GPIO_MODE_INPUT);
    gpio_pullup_en(s_pin);

    /* 3. 等接收完成（整帧约 4~5ms，给 60ms 余量） */
    if (ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(60)) == 0) {
        rmt_disable(s_rx);
        rmt_enable(s_rx);
        return ESP_ERR_TIMEOUT;               /* 传感器没接/没响应 */
    }

    /* 4. 解码 */
    uint16_t lvl[MAX_EDGES];
    uint32_t dur[MAX_EDGES];
    int n = flatten(lvl, dur, MAX_EDGES);
    if (n < 84) return ESP_ERR_INVALID_RESPONSE;   /* 40bit*2 + 头 */

    int i = 0;
    /* 找响应头：80us 低 + 80us 高 */
    for (; i + 1 < n; i++) {
        if (lvl[i] == 0 && dur[i] >= 60 && dur[i] <= 120 &&
            lvl[i + 1] == 1 && dur[i + 1] >= 60 && dur[i + 1] <= 120) {
            i += 2;
            break;
        }
    }
    if (i + 80 > n) return ESP_ERR_INVALID_RESPONSE;

    uint8_t b[5] = {0};
    for (int bit = 0; bit < 40; bit++) {
        if (i + 1 >= n) return ESP_ERR_INVALID_RESPONSE;
        /* 当前应为 50us 低，下一段高电平长度决定 0/1 */
        if (lvl[i] != 0 || dur[i] < 20 || dur[i] > 90) return ESP_ERR_INVALID_RESPONSE;
        uint32_t hi = dur[i + 1];
        if (hi < 8 || hi > 110) return ESP_ERR_INVALID_RESPONSE;
        b[bit / 8] <<= 1;
        if (hi > 45) b[bit / 8] |= 1;
        i += 2;
    }

    uint8_t sum = (uint8_t)(b[0] + b[1] + b[2] + b[3]);
    if (sum != b[4]) {
        ESP_LOGW(TAG, "校验失败 %02X%02X%02X%02X/%02X", b[0], b[1], b[2], b[3], b[4]);
        return ESP_ERR_INVALID_CRC;
    }

    /* 原始帧日志：怀疑读数不对时，串口能直接看到传感器到底吐了什么 */
    static uint8_t s_last[5];
    static int s_cnt;
    if (memcmp(b, s_last, 5) != 0 || (s_cnt++ % 20) == 0) {
        memcpy(s_last, b, 5);
        ESP_LOGI(TAG, "原始帧 %02X %02X %02X %02X 校验 %02X", b[0], b[1], b[2], b[3], b[4]);
    }

    out->humidity    = b[0] + b[1] / 10.0f;
    out->temperature = (b[2] & 0x7f) + (b[3] & 0x7f) / 10.0f;
    if (b[2] & 0x80) {             /* 有的模块用 byte2 最高位表示负温 */
        out->temperature = -out->temperature;
    }
    if (out->humidity > 100.0f || out->temperature < -40.0f || out->temperature > 80.0f) {
        return ESP_ERR_INVALID_RESPONSE;
    }
    return ESP_OK;
}
