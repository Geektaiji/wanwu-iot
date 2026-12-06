idf_component_register(SRCS "main.c" "dht11.c" "wifi_sta.c" "http_api.c" "ble_gatt.c"
                            "minijson.c" "app_cmd.c" "cloud_relay.c"
                       INCLUDE_DIRS "."
                       REQUIRES nvs_flash esp_wifi esp_http_server bt esp_http_client esp-tls
                                esp_driver_rmt esp_driver_ledc esp_driver_gpio esp_timer)

# 诊断开关（默认关；要单独验 BLE 时打开）
# target_compile_definitions(${COMPONENT_LIB} PRIVATE HUB_TEST_NO_WIFI=1 HUB_BLE_SCAN_TEST=1)
