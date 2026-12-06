#pragma once
#include <stdbool.h>
#include <stddef.h>

/* 极简 JSON 取值：只处理扁平对象里的字符串/数字/布尔，够本工程用，
 * 不引入 cJSON（IDF v6 已把它移出核心组件）。 */
bool mjson_str(const char *js, const char *key, char *out, size_t n);
bool mjson_int(const char *js, const char *key, int *out);
bool mjson_dbl(const char *js, const char *key, double *out);
bool mjson_bool(const char *js, const char *key, bool *out);
