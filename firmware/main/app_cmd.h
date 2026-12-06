#pragma once
#include <stddef.h>

/* 统一的命令执行入口：BLE / 本地 HTTP / 云端中继 三处的 JSON 命令都走这里 */
void app_cmd_execute(const char *json);

/* 设备身份：id = MAC 十二位十六进制；token = 首次开机随机生成并存 NVS */
const char *app_device_id(void);
const char *app_device_token(void);
