#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

/* ---- SuperMini 引脚分配（L9110H 双输入直驱，见 app_motor_set）---- */
#define PIN_DHT        5
#define PIN_MOTOR_IA   6      /* L9110H IA：正转 PWM */
#define PIN_MOTOR_IB   7      /* L9110H IB：反转 PWM */
#define PIN_LED_BLUE   8

typedef struct {
    bool    ok;       /* 最近一次读取是否成功 */
    bool    valid;    /* 曾经读到过有效数据 */
    float   t;        /* 摄氏度 */
    float   h;        /* 相对湿度 % */
    int64_t ts_ms;    /* 成功时刻（esp_timer） */
    int     err;      /* 失败原因计数（累计失败次数） */
    int     fails;    /* 连续失败次数 */
} dht_state_t;

typedef struct { bool on; int pwm; }  led_state_t;    /* pwm 0-100 亮度 */
typedef struct { int  dir; int pwm; } motor_state_t;  /* dir 0停 1正转 2反转, pwm 0-100 */
typedef struct {
    bool connected;
    char ssid[33];
    char ip[16];
    int  rssi;
    int  retries;
    bool ap_on;
    char ap_ssid[33];
    char ap_ip[16];
} wifi_state_t;

extern dht_state_t   g_dht;
extern led_state_t   g_led;
extern motor_state_t g_motor;
extern wifi_state_t  g_wifi;

void app_led_set(bool on, int pwm);
void app_motor_set(int dir, int pwm);
int  app_status_json(char *out, size_t n);
