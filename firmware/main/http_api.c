/* HTTP REST API + 内嵌手机网页（浏览器直接可用，App 走后门失败时的后备） */
#include <string.h>
#include <stdio.h>
#include "http_api.h"
#include "app_state.h"
#include "wifi_sta.h"
#include "esp_http_server.h"
#include "esp_log.h"
#include "minijson.h"

static const char *TAG = "HTTP";

static const char *INDEX_HTML =
"<!doctype html><html lang=zh-CN><head><meta charset=utf-8>"
"<meta name=viewport content='width=device-width,initial-scale=1'>"
"<title>C3 Hub</title><style>"
"*{box-sizing:border-box}body{margin:0;padding:14px;font-family:system-ui,'Noto Sans SC',sans-serif;"
"background:#0f1115;color:#e8e8ea}#h{font-size:17px;font-weight:600;margin:0 0 12px}"
".c{background:#181c23;border:1px solid #252a33;border-radius:14px;padding:14px;margin-bottom:12px}"
".t{font-size:12px;color:#8b93a1;letter-spacing:.5px;margin-bottom:8px}"
".v{font-size:34px;font-weight:600;line-height:1.1}.u{font-size:14px;color:#8b93a1;margin-left:3px}"
".row{display:flex;gap:10px}.row>*{flex:1}"
"button{background:#233;border:1px solid #2f3745;color:#dfe3ea;padding:11px 6px;border-radius:11px;"
"font-size:14px;font-family:inherit}button:active{background:#2d3748}"
"button.on{background:#1f6feb;border-color:#1f6feb;color:#fff}"
"input[type=range]{width:100%;accent-color:#1f6feb;margin:10px 0}"
"input[type=text],input[type=password]{width:100%;background:#0d1015;border:1px solid #2a303b;"
"border-radius:9px;color:#e8e8ea;padding:10px;font-size:14px;font-family:inherit;margin-bottom:8px}"
".s{display:flex;justify-content:space-between;font-size:13px;color:#9aa3b2;padding:3px 0}"
".k{color:#6f7889}.net{background:#0d1015;border:1px solid #2a303b;border-radius:9px;padding:9px 11px;"
"margin-bottom:6px;font-size:13px;display:flex;justify-content:space-between}"
"</style></head><body>"
"<div id=h>C3 Sensor Hub</div>"
"<div class=c><div class=t>温湿度 (DHT11)</div><div class=row>"
"<div><div class=v><span id=T>--</span><span class=u>C</span></div></div>"
"<div><div class=v><span id=H>--</span><span class=u>%</span></div></div></div>"
"<div class=s style='margin-top:10px'><span class=k>数据年龄</span><span id=AGE>-</span></div></div>"
"<div class=c><div class=t>LED 亮度</div>"
"<div class=row><button id=B_ON>开</button><button id=B_OFF>关</button></div>"
"<input type=range id=LP min=0 max=100 value=80><div class=s><span class=k>PWM</span><span id=LV>80%</span></div></div>"
"<div class=c><div class=t>电机</div><div class=row>"
"<button id=M_F>正转</button><button id=M_R>反转</button><button id=M_S>停止</button></div>"
"<input type=range id=MP min=0 max=100 value=60><div class=s><span class=k>转速</span><span id=MV>60%</span></div></div>"
"<div class=c><div class=t>网络</div>"
"<div class=s><span class=k>状态</span><span id=WF>-</span></div>"
"<div class=s><span class=k>IP</span><span id=IP>-</span></div>"
"<div class=s><span class=k>信号</span><span id=RS>-</span></div>"
"<div class=s><span class=k>运行</span><span id=UP>-</span></div></div>"
"<div class=c><div class=t>WiFi 配网</div>"
"<button id=B_SCAN style='width:100%;margin-bottom:8px'>扫描附近 WiFi</button>"
"<div id=NETS></div>"
"<input type=text id=SS placeholder='SSID'><input type=password id=PW placeholder='密码'>"
"<button id=B_SAVE style='width:100%'>保存并连接</button></div>"
"<script>"
"const $=i=>document.getElementById(i);"
"async function st(){try{const r=await fetch('/api/status');const d=await r.json();"
"$('T').textContent=d.dht.ok?d.dht.t.toFixed(1):'--';$('H').textContent=d.dht.ok?d.dht.h.toFixed(1):'--';"
"$('AGE').textContent=d.dht.ok?d.dht.age+' 秒前':'读取失败 x'+d.dht.fails;"
"$('WF').textContent=d.wifi?'已连接':'未连接';$('IP').textContent=d.ip;$('RS').textContent=d.rssi+' dBm';"
"const u=d.uptime;$('UP').textContent=Math.floor(u/3600)+'h'+Math.floor(u%3600/60)+'m';"
"$('B_ON').className=d.led.on?'on':'';$('B_OFF').className=d.led.on?'':'on';"
"if(!$('LP').matches(':active')){$('LP').value=d.led.pwm;$('LV').textContent=d.led.pwm+'%';}"
"$('M_F').className=d.motor.dir==1?'on':'';$('M_R').className=d.motor.dir==2?'on':'';"
"if(!$('MP').matches(':active')){$('MP').value=d.motor.pwm;$('MV').textContent=d.motor.pwm+'%';}"
"}catch(e){$('WF').textContent='连接失败'}}"
"function post(p,b){return fetch(p,{method:'POST',headers:{'Content-Type':'application/json'},"
"body:JSON.stringify(b)}).then(st)}"
"$('B_ON').onclick=()=>post('/api/led',{on:1,pwm:+$('LP').value});"
"$('B_OFF').onclick=()=>post('/api/led',{on:0,pwm:0});"
"$('LP').oninput=()=>$('LV').textContent=$('LP').value+'%';"
"$('LP').onchange=()=>post('/api/led',{on:1,pwm:+$('LP').value});"
"$('MP').oninput=()=>$('MV').textContent=$('MP').value+'%';"
"$('MP').onchange=()=>post('/api/motor',{dir:+$('MV').dataset.d||1,pwm:+$('MP').value});"
"function mot(d){$('MV').dataset.d=d;post('/api/motor',{dir:d,pwm:+$('MP').value})}"
"$('M_F').onclick=()=>mot(1);$('M_R').onclick=()=>mot(2);$('M_S').onclick=()=>mot(0);"
"$('B_SCAN').onclick=async()=>{const r=await fetch('/api/scan');const d=await r.json();"
"const box=$('NETS');box.innerHTML='';"
"(d.nets||[]).forEach(n=>{const e=document.createElement('div');e.className='net';"
"e.innerHTML='<span>'+n.ssid+'</span><span class=k>'+n.rssi+'</span>';"
"e.onclick=()=>{$('SS').value=n.ssid};box.appendChild(e)})};"
"$('B_SAVE').onclick=async()=>{await post('/api/wifi',{ssid:$('SS').value,pass:$('PW').value});"
"$('WF').textContent='正在连接...'};"
"st();setInterval(st,2000);"
"</script></body></html>";

static int read_body(httpd_req_t *r, char *buf, size_t n)
{
    size_t len = r->content_len;
    if (len >= n) len = n - 1;
    size_t got = 0;
    while (got < len) {
        int k = httpd_req_recv(r, buf + got, len - got);
        if (k <= 0) return -1;
        got += k;
    }
    buf[got] = 0;
    return (int)got;
}

static void send_json(httpd_req_t *r, const char *js)
{
    httpd_resp_set_type(r, "application/json");
    httpd_resp_set_hdr(r, "Access-Control-Allow-Origin", "*");
    httpd_resp_sendstr(r, js);
}

static esp_err_t h_index(httpd_req_t *r)
{
    httpd_resp_set_type(r, "text/html; charset=utf-8");
    return httpd_resp_send(r, INDEX_HTML, strlen(INDEX_HTML));
}

static esp_err_t h_status(httpd_req_t *r)
{
    static char buf[512];
    app_status_json(buf, sizeof(buf));
    send_json(r, buf);
    return ESP_OK;
}

static esp_err_t h_led(httpd_req_t *r)
{
    char body[256];
    if (read_body(r, body, sizeof(body)) < 0) return httpd_resp_send_500(r);

    bool on = g_led.on, has_on = false, bv;
    int pwm = g_led.pwm, iv;
    if (mjson_bool(body, "on", &bv))            { on = bv; has_on = true; }
    else if (mjson_int(body, "on", &iv))        { on = iv != 0; has_on = true; }
    bool has_pwm = mjson_int(body, "pwm", &iv);
    if (has_pwm) pwm = iv;
    if (has_pwm && !has_on) on = true;   /* 只给 pwm 就默认开 */

    app_led_set(on, pwm);

    char out[96];
    snprintf(out, sizeof(out), "{\"ok\":1,\"led\":{\"on\":%d,\"pwm\":%d}}", g_led.on, g_led.pwm);
    send_json(r, out);
    return ESP_OK;
}

static esp_err_t h_motor(httpd_req_t *r)
{
    char body[256];
    if (read_body(r, body, sizeof(body)) < 0) return httpd_resp_send_500(r);

    int dir = g_motor.dir, pwm = g_motor.pwm, iv;
    if (mjson_int(body, "dir", &iv)) dir = iv;
    if (mjson_int(body, "pwm", &iv)) pwm = iv;
    app_motor_set(dir, pwm);

    char out[96];
    snprintf(out, sizeof(out), "{\"ok\":1,\"motor\":{\"dir\":%d,\"pwm\":%d}}", g_motor.dir, g_motor.pwm);
    send_json(r, out);
    return ESP_OK;
}

static esp_err_t h_scan(httpd_req_t *r)
{
    static char buf[1200];
    wifi_sta_scan_json(buf, sizeof(buf));
    send_json(r, buf);
    return ESP_OK;
}

static esp_err_t h_wifi(httpd_req_t *r)
{
    char body[256];
    if (read_body(r, body, sizeof(body)) < 0) return httpd_resp_send_500(r);

    char ssid[33] = {0}, pass[65] = {0};
    bool has_ssid = mjson_str(body, "ssid", ssid, sizeof(ssid));
    mjson_str(body, "pass", pass, sizeof(pass));

    esp_err_t err = has_ssid ? wifi_sta_set_credentials(ssid, pass) : ESP_ERR_INVALID_ARG;

    char out[96];
    snprintf(out, sizeof(out), "{\"ok\":%d,\"err\":\"%s\"}",
             err == ESP_OK, err == ESP_OK ? "" : esp_err_to_name(err));
    send_json(r, out);
    return ESP_OK;
}

esp_err_t http_api_start(void)
{
    httpd_config_t cfg = HTTPD_DEFAULT_CONFIG();
    cfg.server_port      = 80;
    cfg.max_uri_handlers = 8;
    cfg.stack_size       = 6144;
    cfg.lru_purge_enable = true;
    cfg.uri_match_fn     = httpd_uri_match_wildcard;

    httpd_handle_t srv = NULL;
    esp_err_t err = httpd_start(&srv, &cfg);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "httpd_start: %s", esp_err_to_name(err));
        return err;
    }

    static const httpd_uri_t uris[] = {
        { .uri = "/",           .method = HTTP_GET,  .handler = h_index  },
        { .uri = "/api/status", .method = HTTP_GET,  .handler = h_status },
        { .uri = "/api/scan",   .method = HTTP_GET,  .handler = h_scan   },
        { .uri = "/api/led",    .method = HTTP_POST, .handler = h_led    },
        { .uri = "/api/motor",  .method = HTTP_POST, .handler = h_motor  },
        { .uri = "/api/wifi",   .method = HTTP_POST, .handler = h_wifi   },
    };
    for (size_t i = 0; i < sizeof(uris) / sizeof(uris[0]); i++) {
        httpd_register_uri_handler(srv, &uris[i]);
    }
    ESP_LOGI(TAG, "HTTP 服务已启动 :80");
    return ESP_OK;
}
