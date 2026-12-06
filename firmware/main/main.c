/*
 * C3 Sensor Hub —— WiFi(HTTP) + BLE(GATT) 双通道 温湿度/灯/电机 控制器
 */
#include <stdio.h>
#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "driver/gpio.h"
#include "driver/ledc.h"
#include "esp_log.h"
#include "esp_timer.h"
#include "esp_system.h"
#include "nvs_flash.h"

#include "app_state.h"
#include "app_cmd.h"
#include "dht11.h"
#include "wifi_sta.h"
#include "ble_gatt.h"
#include "http_api.h"
#include "cloud_relay.h"

static const char *TAG = "HUB";
#define FW_VER "1.0.0"

dht_state_t   g_dht;
led_state_t   g_led;
motor_state_t g_motor;
wifi_state_t  g_wifi;

#define LEDC_TIMER      LEDC_TIMER_0    /* 蓝灯 5kHz */
#define LEDC_MOTOR_TIMER LEDC_TIMER_1   /* L9110H 建议 <=1kHz，单独一个定时器 */
#define LEDC_MODE       LEDC_LOW_SPEED_MODE
#define LEDC_CH_LED     LEDC_CHANNEL_0
#define LEDC_CH_IA      LEDC_CHANNEL_1
#define LEDC_CH_IB      LEDC_CHANNEL_2
#define LEDC_BITS       LEDC_TIMER_10_BIT
#define LEDC_FREQ_HZ    5000
#define MOTOR_FREQ_HZ   1000
#define DUTY_MAX        1023

static void clamp_pct(int *v)
{
    if (*v < 0)   *v = 0;
    if (*v > 100) *v = 100;
}

void app_led_set(bool on, int pwm)
{
    clamp_pct(&pwm);
    g_led.on = on;
    g_led.pwm = pwm;
    /* 蓝灯低电平点亮：通道开 output_invert，duty 0=灭，duty 满=最亮 */
    uint32_t duty = on ? (uint32_t)(pwm * DUTY_MAX / 100) : 0;
    ledc_set_duty(LEDC_MODE, LEDC_CH_LED, duty);
    ledc_update_duty(LEDC_MODE, LEDC_CH_LED);
}

void app_motor_set(int dir, int pwm)
{
    clamp_pct(&pwm);
    if (dir != 1 && dir != 2) {
        dir = 0;      /* 停转：两路输出归零，但 pwm 保留为"设定值"，App 才能回显百分比 */
    }
    g_motor.dir = dir;
    g_motor.pwm = pwm;

    /* L9110H：没有使能脚，方向 + 占空比都靠 IA/IB 两路 PWM
     *   正转 IA=pwm  IB=0     反转 IA=0  IB=pwm     停止 两路都 0（滑行） */
    uint32_t da = 0, db = 0;
    if (dir == 1)      da = (uint32_t)(pwm * DUTY_MAX / 100);
    else if (dir == 2) db = (uint32_t)(pwm * DUTY_MAX / 100);

    ledc_set_duty(LEDC_MODE, LEDC_CH_IA, da);
    ledc_set_duty(LEDC_MODE, LEDC_CH_IB, db);
    ledc_update_duty(LEDC_MODE, LEDC_CH_IA);
    ledc_update_duty(LEDC_MODE, LEDC_CH_IB);
    ESP_LOGI("MOTOR", "dir=%d pwm=%d%%  IA_duty=%u IB_duty=%u (满量程 %d)",
             dir, pwm, (unsigned)da, (unsigned)db, DUTY_MAX);
}

int app_status_json(char *out, size_t n)
{
    char td[16] = "null", hd[16] = "null";
    if (g_dht.ok) {
        snprintf(td, sizeof(td), "%.1f", g_dht.t);
        snprintf(hd, sizeof(hd), "%.1f", g_dht.h);
    }
    int age = -1;
    if (g_dht.ok) {
        age = (int)((esp_timer_get_time() / 1000 - g_dht.ts_ms) / 1000);
    }
    return snprintf(out, n,
        "{\"ok\":1,\"dev\":\"c3-hub\",\"fw\":\"%s\",\"uptime\":%lld,"
        "\"id\":\"%s\",\"tok\":\"%s\","
        "\"wifi\":%d,\"ssid\":\"%s\",\"ip\":\"%s\",\"rssi\":%d,"
        "\"ap\":%d,\"apssid\":\"%s\",\"apip\":\"%s\","
        "\"dht\":{\"ok\":%d,\"t\":%s,\"h\":%s,\"age\":%d,\"fails\":%d},"
        "\"led\":{\"on\":%d,\"pwm\":%d},"
        "\"motor\":{\"dir\":%d,\"pwm\":%d}}",
        FW_VER, esp_timer_get_time() / 1000000,
        app_device_id(), app_device_token(),
        g_wifi.connected, g_wifi.ssid, g_wifi.ip, g_wifi.rssi,
        g_wifi.ap_on, g_wifi.ap_ssid, g_wifi.ap_ip,
        g_dht.ok, td, hd, age, g_dht.fails,
        g_led.on, g_led.pwm,
        g_motor.dir, g_motor.pwm);
}

#define PIN_BOOT 9

/* 长按 BOOT 3 秒 = 清除配网信息，重新开放配网热点 */
static void boot_key_task(void *arg)
{
    gpio_config_t io = {
        .pin_bit_mask = 1ULL << PIN_BOOT,
        .mode = GPIO_MODE_INPUT,
        .pull_up_en = GPIO_PULLUP_ENABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    gpio_config(&io);
    int held = 0;
    while (1) {
        if (gpio_get_level(PIN_BOOT) == 0) {
            if (++held == 30) {          /* 100ms x 30 = 3s */
                ESP_LOGW(TAG, "检测到 BOOT 长按，清除配网");
                wifi_sta_clear_credentials();
                held = 0;
            }
        } else {
            held = 0;
        }
        vTaskDelay(pdMS_TO_TICKS(100));
    }
}

static void dht_task(void *arg)
{
    while (1) {
        dht11_sample_t s;
        esp_err_t err = dht11_read(&s);
        if (err == ESP_OK) {
            g_dht.ok    = true;
            g_dht.valid = true;
            g_dht.t     = s.temperature;
            g_dht.h     = s.humidity;
            g_dht.ts_ms = esp_timer_get_time() / 1000;
            g_dht.fails = 0;
            ESP_LOGI(TAG, "DHT11  T=%.1fC  H=%.1f%%", s.temperature, s.humidity);
        } else {
            g_dht.ok = false;
            g_dht.err++;
            g_dht.fails++;
            if (g_dht.fails <= 3 || (g_dht.fails % 20) == 0) {
                ESP_LOGW(TAG, "DHT11 读取失败 (%s)，连续 %d 次", esp_err_to_name(err), g_dht.fails);
            }
        }
        vTaskDelay(pdMS_TO_TICKS(3000));   /* DHT11 采样间隔 >=1s，3s 稳妥 */
    }
}

static void gpio_pwm_init(void)
{
    ledc_timer_config_t t = {
        .speed_mode      = LEDC_MODE,
        .duty_resolution = LEDC_BITS,
        .timer_num       = LEDC_TIMER,
        .freq_hz         = LEDC_FREQ_HZ,
        .clk_cfg         = LEDC_AUTO_CLK,
    };
    ledc_timer_config(&t);

    ledc_timer_config_t tm = {
        .speed_mode      = LEDC_MODE,
        .duty_resolution = LEDC_BITS,
        .timer_num       = LEDC_MOTOR_TIMER,
        .freq_hz         = MOTOR_FREQ_HZ,
        .clk_cfg         = LEDC_AUTO_CLK,
    };
    ledc_timer_config(&tm);

    ledc_channel_config_t led = {
        .gpio_num   = PIN_LED_BLUE,
        .speed_mode = LEDC_MODE,
        .channel    = LEDC_CH_LED,
        .timer_sel  = LEDC_TIMER,
        .duty       = 0,
        .hpoint     = 0,
        .flags.output_invert = 1,   /* 蓝灯低电平点亮 */
    };
    ledc_channel_config(&led);

    ledc_channel_config_t ia = {
        .gpio_num   = PIN_MOTOR_IA,
        .speed_mode = LEDC_MODE,
        .channel    = LEDC_CH_IA,
        .timer_sel  = LEDC_MOTOR_TIMER,
        .duty       = 0,
        .hpoint     = 0,
        .flags.output_invert = 0,
    };
    ledc_channel_config(&ia);

    ledc_channel_config_t ib = {
        .gpio_num   = PIN_MOTOR_IB,
        .speed_mode = LEDC_MODE,
        .channel    = LEDC_CH_IB,
        .timer_sel  = LEDC_MOTOR_TIMER,
        .duty       = 0,
        .hpoint     = 0,
        .flags.output_invert = 0,
    };
    ledc_channel_config(&ib);
}

void app_main(void)
{
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        nvs_flash_erase();
        nvs_flash_init();
    }

    gpio_pwm_init();
    app_led_set(false, 0);
    app_motor_set(0, 0);

    /* DHT11 挂在 GPIO5，用 RMT 硬件捕获，不关中断 */
    ESP_ERROR_CHECK(dht11_init(PIN_DHT));

    xTaskCreate(dht_task, "dht", 3072, NULL, 5, NULL);

    /* 先起 WiFi（有配网信息就连，没有就等着 BLE/HTTP 配网） */
#ifdef HUB_TEST_NO_WIFI
    ESP_LOGW(TAG, "!! 测试模式：WiFi/HTTP 已临时关闭 !!");
#else
    wifi_sta_start();

    /* HTTP 服务，端口 80 */
    http_api_start();
#endif

    xTaskCreate(boot_key_task, "boot_key", 3072, NULL, 3, NULL);

    /* BLE GATT：配网 + 近场控制 */
    ble_gatt_start();

    /* 云端中继：公网远程控制（设备主动出站，穿 NAT） */
    cloud_relay_start();

    ESP_LOGI(TAG, "C3 Sensor Hub %s 就绪", FW_VER);
}
