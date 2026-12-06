#pragma once
#include <stdbool.h>
#include <stddef.h>
#include "esp_err.h"

esp_err_t wifi_sta_start(void);
bool      wifi_sta_has_credentials(char *ssid, size_t n);
esp_err_t wifi_sta_set_credentials(const char *ssid, const char *pass);
void      wifi_sta_clear_credentials(void);
int       wifi_sta_scan_json(char *out, size_t n);   /* 返回写入长度，<0 出错 */
