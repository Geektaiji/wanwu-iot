package com.geektaiji.c3hub;

import android.os.SystemClock;

import org.json.JSONObject;

/**
 * 设备状态统一模型：BLE notify JSON 与 HTTP /api/status 两种格式都归到这里。
 * dht 读数可能缺失（DHT11 未接/读失败），用 hasT / hasH 表示"有没有值"，UI 显示 "--"。
 */
final class HubState {

    boolean dhtOk;
    boolean hasT, hasH;
    double t, h;

    int ledOn;      // 0/1
    int ledPwm;     // 0-100
    int motorDir;   // 0 停 1 正转 2 反转
    int motorPwm;   // 0-100

    int wifi;       // 0/1
    boolean apKnown;    // HTTP 里是否有 ap 字段
    int ap;             // 0/1 设备自带热点(SoftAP)是否开启
    String apSsid = ""; // 热点 SSID，通常 C3-SensorHub
    String apIp = "";   // 热点网段网关，通常 192.168.4.1
    String ssid = "";
    String ip = "";
    int rssi = 0;

    int devAgeSec = -1;     // HTTP 里 dht.age
    String fw = "";
    String id = "";         // 设备 id（MAC 12 位），远程控制用
    String tok = "";        // 设备访问 token，远程控制用
    long stampMs;           // 收到时刻（elapsedRealtime）

    /** 中继返回：{"ok":1,"online":1,"age":1,"status":{...设备原始状态...}} */
    static HubState fromCloud(String raw) throws Exception {
        JSONObject o = new JSONObject(raw);
        if (o.optInt("ok", 0) != 1) throw new Exception("relay ok=0");
        JSONObject st = o.optJSONObject("status");
        if (st == null) throw new Exception("offline");
        return fromHttp(st.toString());
    }

    /** BLE: {"t":24.5,"h":45.0,"dhtOk":1,"led":80,"ledOn":1,"dir":1,"pwm":60,...} */
    static HubState fromBle(String raw) throws Exception {
        JSONObject o = new JSONObject(raw);
        HubState s = new HubState();
        s.dhtOk = o.optInt("dhtOk", 0) == 1;
        if (!o.isNull("t") && o.has("t")) {
            s.t = o.optDouble("t", Double.NaN);
            s.hasT = !Double.isNaN(s.t);
        }
        if (!o.isNull("h") && o.has("h")) {
            s.h = o.optDouble("h", Double.NaN);
            s.hasH = !Double.isNaN(s.h);
        }
        if (!s.hasT && !s.hasH) s.dhtOk = false;
        s.ledPwm = o.optInt("led", 0);
        s.ledOn = o.optInt("ledOn", 0);
        s.motorDir = o.optInt("dir", 0);
        s.motorPwm = o.optInt("pwm", 0);
        s.wifi = o.optInt("wifi", 0);
        s.ip = o.optString("ip", "");
        s.ssid = o.optString("ssid", "");
        s.rssi = o.optInt("rssi", 0);
        s.id = o.optString("id", "");
        s.tok = o.optString("tok", "");
        s.stampMs = SystemClock.elapsedRealtime();
        return s;
    }

    /** HTTP: {"ok":1,"dht":{"ok":1,"t":24.5,"h":45.0,"age":3},"led":{"on":1,"pwm":80},"motor":{...}} */
    static HubState fromHttp(String raw) throws Exception {
        JSONObject o = new JSONObject(raw);
        if (o.optInt("ok", 0) != 1) throw new Exception("device replied ok=0");
        HubState s = new HubState();

        JSONObject dht = o.optJSONObject("dht");
        if (dht != null) {
            s.dhtOk = dht.optInt("ok", 0) == 1;
            if (!dht.isNull("t")) {
                s.t = dht.optDouble("t", Double.NaN);
                s.hasT = !Double.isNaN(s.t);
            }
            if (!dht.isNull("h")) {
                s.h = dht.optDouble("h", Double.NaN);
                s.hasH = !Double.isNaN(s.h);
            }
            s.devAgeSec = dht.optInt("age", -1);
        }

        JSONObject led = o.optJSONObject("led");
        if (led != null) {
            s.ledOn = led.optInt("on", 0);
            s.ledPwm = led.optInt("pwm", 0);
        }
        JSONObject mot = o.optJSONObject("motor");
        if (mot != null) {
            s.motorDir = mot.optInt("dir", 0);
            s.motorPwm = mot.optInt("pwm", 0);
        }
        s.wifi = o.optInt("wifi", 0);
        s.ssid = o.optString("ssid", "");
        s.ip = o.optString("ip", "");
        s.rssi = o.optInt("rssi", 0);
        s.fw = o.optString("fw", "");
        s.id = o.optString("id", "");
        s.tok = o.optString("tok", "");
        if (o.has("ap")) {
            s.apKnown = true;
            s.ap = o.optInt("ap", 0);
            s.apSsid = o.optString("apssid", "");
            s.apIp = o.optString("apip", "");
        }
        s.stampMs = SystemClock.elapsedRealtime();
        return s;
    }

    static String fmt1(double v) {
        return String.format(java.util.Locale.US, "%.1f", v);
    }
}
