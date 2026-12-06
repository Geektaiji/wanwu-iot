package com.geektaiji.c3hub;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * BLE 通道：扫描 C3-SensorHub、连接 GATT、negotiate MTU 512、打开 TX 通知、写 RX 命令。
 * 设备是 Nordic UART 风格的自定义 service，不是标准 NUS。
 */
final class BleLink {

    private static final String TAG = "BleLink";

    static final UUID SVC  = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID RX   = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID TX   = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static final String DEVICE_NAME = "C3-SensorHub";

    interface Listener {
        void onBleConnecting(String addr);
        void onBleReady(String name, int mtu);
        void onBleStatus(HubState s);
        void onBleClosed(String reason);
        void onBleNote(String msg);
    }

    interface ScanCb {
        void onDone(List<Entry> list, String error);
    }

    static final class Entry {
        String name;
        String addr;
        int rssi;

        String label() {
            return name + "    " + addr + "    " + rssi + " dBm";
        }
    }

    private final Context ctx;
    private final Listener l;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rx, tx;
    private String name = "";
    private String addr = "";
    private int mtu = 23;
    private boolean ready;

    /** 有些适配器/模拟器对 connectGatt 完全不回调，必须自己兜底，否则界面永远停在"连接中"。 */
    private final Runnable connTimeout;

    BleLink(Context ctx, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.l = l;
        this.connTimeout = () -> {
            if (ready || gatt == null) return;
            try {
                gatt.disconnect();
                gatt.close();
            } catch (Exception ignored) {
            }
            gatt = null;
            rx = null;
            tx = null;
            l.onBleClosed("连接超时（10 秒未收到 GATT 回调）");
        };
    }

    // ---------------------------------------------------------------- scan

    @SuppressLint("MissingPermission")
    void scan(final ScanCb cb) {
        final BluetoothAdapter ad = adapter();
        if (ad == null) {
            cb.onDone(null, "本机没有蓝牙适配器");
            return;
        }
        if (!ad.isEnabled()) {
            cb.onDone(null, "蓝牙未开启，请先在系统设置里打开蓝牙");
            return;
        }
        BluetoothLeScanner sc;
        try {
            sc = ad.getBluetoothLeScanner();
        } catch (SecurityException e) {
            cb.onDone(null, "缺少蓝牙权限");
            return;
        }
        if (sc == null) {
            cb.onDone(null, "蓝牙扫描服务不可用（可能正在关闭蓝牙）");
            return;
        }

        final Map<String, Entry> found = new LinkedHashMap<>();
        final boolean[] done = {false};

        final ScanCallback cbk = new ScanCallback() {
            @Override
            public void onScanResult(int type, ScanResult r) {
                if (r == null || r.getDevice() == null) return;
                BluetoothDevice d = r.getDevice();
                String nm = null;
                if (r.getScanRecord() != null) nm = r.getScanRecord().getDeviceName();
                if (nm == null || nm.trim().isEmpty()) {
                    try {
                        nm = d.getName();
                    } catch (SecurityException ignored) {
                    }
                }
                if (nm == null || nm.trim().isEmpty()) return;
                Entry e = new Entry();
                e.name = nm.trim();
                e.addr = d.getAddress();
                e.rssi = r.getRssi();
                found.put(e.addr, e);
            }

            @Override
            public void onScanFailed(int errorCode) {
                if (done[0]) return;
                done[0] = true;
                cb.onDone(null, "扫描失败，错误码 " + errorCode);
            }
        };

        try {
            ScanSettings st = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            sc.startScan(null, st, cbk);
        } catch (SecurityException e) {
            cb.onDone(null, "缺少蓝牙权限");
            return;
        } catch (Exception e) {
            cb.onDone(null, "无法开始扫描：" + e.getClass().getSimpleName());
            return;
        }

        ui.postDelayed(() -> {
            if (done[0]) return;
            done[0] = true;
            try {
                sc.stopScan(cbk);
            } catch (Exception ignored) {
            }
            List<Entry> list = new ArrayList<>(found.values());
            Collections.sort(list, (a, b) -> {
                boolean pa = a.name.startsWith(DEVICE_NAME);
                boolean pb = b.name.startsWith(DEVICE_NAME);
                if (pa != pb) return pa ? -1 : 1;
                return b.rssi - a.rssi;
            });
            cb.onDone(list, null);
        }, 5000);
    }

    static BluetoothAdapter adapter() {
        try {
            return BluetoothAdapter.getDefaultAdapter();
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------- connect

    @SuppressLint("MissingPermission")
    void connect(String address, String devName) {
        close();
        BluetoothAdapter ad = adapter();
        if (ad == null) {
            l.onBleClosed("本机没有蓝牙适配器");
            return;
        }
        if (!ad.isEnabled()) {
            l.onBleClosed("蓝牙未开启，请先打开蓝牙");
            return;
        }
        BluetoothDevice dev;
        try {
            dev = ad.getRemoteDevice(address);
        } catch (Exception e) {
            l.onBleClosed("设备地址无效：" + address);
            return;
        }
        addr = address;
        name = devName == null ? "" : devName;
        ready = false;
        l.onBleConnecting(address);
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                gatt = dev.connectGatt(ctx, false, cbk, BluetoothDevice.TRANSPORT_LE);
            } else {
                gatt = dev.connectGatt(ctx, false, cbk);
            }
        } catch (SecurityException e) {
            gatt = null;
            l.onBleClosed("缺少蓝牙连接权限");
        } catch (Exception e) {
            gatt = null;
            l.onBleClosed("连接失败：" + e.getClass().getSimpleName());
        }
        if (gatt == null) {
            l.onBleClosed("无法建立 GATT 连接");
        } else {
            ui.postDelayed(connTimeout, 10000);
        }
    }

    boolean isReady() {
        return ready && gatt != null;
    }

    String deviceName() {
        return name.isEmpty() ? DEVICE_NAME : name;
    }

    String address() {
        return addr;
    }

    @SuppressLint("MissingPermission")
    void disconnect() {
        addr = "";
        ui.removeCallbacks(connTimeout);
        try {
            if (gatt != null) {
                gatt.disconnect();
                gatt.close();
            }
        } catch (Exception ignored) {
        }
        gatt = null;
        rx = null;
        tx = null;
        ready = false;
    }

    void close() {
        disconnect();
    }

    // ----------------------------------------------------------------- gatt

    private final BluetoothGattCallback cbk = new BluetoothGattCallback() {

        @SuppressLint("MissingPermission")
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            if (newState == BluetoothGatt.STATE_CONNECTED) {
                Log.i(TAG, "connected, discovering services");
                try {
                    g.discoverServices();
                } catch (SecurityException e) {
                    l.onBleClosed("缺少蓝牙权限");
                } catch (Exception e) {
                    l.onBleClosed("服务发现失败：" + e.getClass().getSimpleName());
                }
            } else if (newState == BluetoothGatt.STATE_DISCONNECTED) {
                ready = false;
                ui.removeCallbacks(connTimeout);
                try {
                    g.close();
                } catch (Exception ignored) {
                }
                if (gatt == g) gatt = null;
                rx = null;
                tx = null;
                l.onBleClosed(status == 133 ? "连接被设备拒绝(133)" : "BLE 连接断开");
            }
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                l.onBleClosed("服务发现失败(status " + status + ")");
                return;
            }
            BluetoothGattService svc = g.getService(SVC);
            if (svc == null) {
                l.onBleClosed("设备未提供 C3 服务（UUID 不匹配）");
                return;
            }
            rx = svc.getCharacteristic(RX);
            tx = svc.getCharacteristic(TX);
            if (rx == null || tx == null) {
                l.onBleClosed("C3 服务缺少 RX/TX 特征");
                return;
            }
            boolean asked = false;
            try {
                asked = g.requestMtu(512);
            } catch (Exception ignored) {
            }
            if (!asked) {
                l.onBleNote("MTU 协商请求被忽略，按默认 MTU 继续");
                enableNotify(g);
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int newMtu, int status) {
            mtu = newMtu;
            l.onBleNote("MTU = " + newMtu);
            enableNotify(g);
        }

        @SuppressLint("MissingPermission")
        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            if (!CCCD.equals(d.getUuid())) return;
            if (status != BluetoothGatt.GATT_SUCCESS) {
                l.onBleClosed("开启通知失败(status " + status + ")");
                return;
            }
            ready = true;
            ui.removeCallbacks(connTimeout);
            l.onBleReady(deviceName(), mtu);
            try {
                JSONObject o = new JSONObject();
                o.put("cmd", "status");
                write(o);
            } catch (Exception ignored) {
            }
        }

        // API < 33
        @Deprecated
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (!TX.equals(ch.getUuid())) return;
            handlePayload(ch.getValue());
        }

        // API >= 33
        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            if (!TX.equals(ch.getUuid())) return;
            handlePayload(value);
        }
    };

    private void handlePayload(byte[] value) {
        if (value == null || value.length == 0) return;
        String s = new String(value, StandardCharsets.UTF_8).trim();
        if (!s.startsWith("{")) return;
        try {
            HubState st = HubState.fromBle(s);
            l.onBleStatus(st);
        } catch (Exception e) {
            Log.w(TAG, "bad status json: " + s, e);
        }
    }

    @SuppressLint("MissingPermission")
    private void enableNotify(BluetoothGatt g) {
        if (tx == null) return;
        try {
            g.setCharacteristicNotification(tx, true);
            BluetoothGattDescriptor d = tx.getDescriptor(CCCD);
            if (d == null) {
                ready = true;
                l.onBleReady(deviceName(), mtu);
                return;
            }
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            } else {
                d.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                g.writeDescriptor(d);
            }
        } catch (SecurityException e) {
            l.onBleClosed("缺少蓝牙权限");
        } catch (Exception e) {
            l.onBleClosed("开启通知异常：" + e.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------------- write

    @SuppressLint("MissingPermission")
    boolean write(JSONObject o) {
        return write(o.toString());
    }

    @SuppressLint("MissingPermission")
    boolean write(String json) {
        if (gatt == null || rx == null || !ready) return false;
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        boolean ok;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                int props = rx.getProperties();
                int wt = (props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                        ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE;
                ok = gatt.writeCharacteristic(rx, b, wt) == BluetoothGatt.GATT_SUCCESS;
            } else {
                int props = rx.getProperties();
                rx.setWriteType((props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
                        ? BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        : BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                rx.setValue(b);
                ok = gatt.writeCharacteristic(rx);
            }
        } catch (Exception e) {
            Log.w(TAG, "write failed", e);
            ok = false;
        }
        Log.d(TAG, "write " + (ok ? "ok" : "fail") + " " + json);
        return ok;
    }

    String mtuText() {
        return String.format(Locale.US, "MTU %d", mtu);
    }
}
