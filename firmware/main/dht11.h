#pragma once
#include <stdint.h>
#include "esp_err.h"

typedef struct {
    float temperature;
    float humidity;
} dht11_sample_t;

esp_err_t dht11_init(int gpio_num);
esp_err_t dht11_read(dht11_sample_t *out);
