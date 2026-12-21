package com.ocean.segmentation;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 極簡 MAVLink TCP server（預設 port 5760）：
 * 電腦端 pymavlink 透過 `adb forward tcp:5760 tcp:5760` 連到手機 localhost:5760，
 * 送 COMMAND_LONG：
 *   MAV_CMD_IMAGE_START_CAPTURE (2000) → 通知服務開始「相機拍照」
 *   MAV_CMD_IMAGE_STOP_CAPTURE  (2001) → 通知服務停止
 * 並回 COMMAND_ACK、定期送 HEARTBEAT (MAV_TYPE_CAMERA)。
 */
public class MavlinkTcpBridge {

    public interface Listener {
        void onStartCapture();
        void onStopCapture();
        // 飛控/模擬飛控回報的飛行狀態（armed + 高度 m）
        void onFcTelemetry(boolean armed, double altitudeMeters);
    }

    public interface StatusProvider {
        String getStatusText();
    }

    public static final int PORT = 5760;
    private static final int SYSID = 1;
    private static final int COMPID = 100; // MAV_COMP_ID_CAMERA
    private static final int MSG_ID_HEARTBEAT = 0;
    private static final int MSG_ID_GLOBAL_POSITION_INT = 33;
    private static final int MSG_ID_VFR_HUD = 74;
    private static final int MSG_ID_COMMAND_LONG = 76;
    private static final int MSG_ID_COMMAND_ACK = 77;
    private static final int MSG_ID_STATUSTEXT = 253;
    private static final int MAV_MODE_FLAG_SAFETY_ARMED = 0x80;
    private static final int CMD_IMAGE_START_CAPTURE = 2000;
    private static final int CMD_IMAGE_STOP_CAPTURE = 2001;
    // 自訂查詢狀態命令：回覆 COMMAND_ACK 後送 STATUSTEXT "CAP RUN=.. PRO=.. CAM=.. N=.. ERR=.."
    public static final int CMD_REQUEST_CAPTURE_STATUS = 31000;
    private static final byte MAV_TYPE_CAMERA = 30;
    private static final byte MAV_AUTOPILOT_INVALID = 8;
    private static final byte MAV_STATE_ACTIVE = 4;

    private final Listener listener;
    private final StatusProvider statusProvider;
    private volatile boolean lastFcArmed = false;
    private volatile double lastFcAltitude = 0.0;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public MavlinkTcpBridge(Listener listener, StatusProvider statusProvider) {
        this.listener = listener;
        this.statusProvider = statusProvider;
    }

    public void start() {
        if (running) return;
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "MavlinkTcpBridge");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (Exception ignored) {
        }
        serverSocket = null;
    }

    private void acceptLoop() {
        try {
            ServerSocket ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("0.0.0.0", PORT));
            serverSocket = ss;
            SessionLog.log(null, "MAVLink TCP listening on " + PORT);
            while (running) {
                final Socket client;
                try {
                    client = ss.accept();
                } catch (Exception e) {
                    if (!running) break;
                    continue;
                }
                // 每個 client 獨立 thread，避免舊連線卡住時新連線收不到 heartbeat
                Thread clientThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        handleClient(client);
                    }
                }, "MavlinkClient");
                clientThread.setDaemon(true);
                clientThread.start();
            }
        } catch (Exception e) {
            android.util.Log.e("AutoCapture50MP", "MAVLink TCP server failed: " + e, e);
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setTcpNoDelay(true);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();
            byte[] buf = new byte[8192];
            int len = 0;
            int seq = 0;
            long lastHeartbeat = 0L;
            long lastStatus = 0L;
            while (running && !socket.isClosed()) {
                long now = System.currentTimeMillis();
                if (now - lastHeartbeat >= 1000L) {
                    sendHeartbeat(out, seq++);
                    lastHeartbeat = now;
                }
                if (now - lastStatus >= 1000L) {
                    sendStatus(out, seq++);
                    lastStatus = now;
                }
                socket.setSoTimeout(200);
                int n;
                try {
                    n = in.read(buf, len, buf.length - len);
                } catch (java.net.SocketTimeoutException timeout) {
                    continue;
                }
                if (n < 0) break;
                len += n;
                int pos = 0;
                while (pos < len) {
                    int magic = buf[pos] & 0xFF;
                    if (magic != 0xFE && magic != 0xFD) {
                        pos++;
                        continue;
                    }
                    int plen;
                    int msgid;
                    int payloadOffset;
                    int frameLen;
                    if (magic == 0xFE) {
                        if (len - pos < 2) break;
                        plen = buf[pos + 1] & 0xFF;
                        if (len - pos < 8 + plen) break;
                        msgid = buf[pos + 5] & 0xFF;
                        payloadOffset = pos + 6;
                        frameLen = 8 + plen;
                    } else {
                        if (len - pos < 10) break;
                        plen = buf[pos + 1] & 0xFF;
                        int incompat = buf[pos + 2] & 0xFF;
                        int sigLen = (incompat & 0x01) != 0 ? 13 : 0;
                        frameLen = 10 + plen + 2 + sigLen;
                        if (len - pos < frameLen) break;
                        msgid = (buf[pos + 7] & 0xFF)
                                | ((buf[pos + 8] & 0xFF) << 8)
                                | ((buf[pos + 9] & 0xFF) << 16);
                        payloadOffset = pos + 10;
                    }
                    // MAVLink2 會省略結尾為 0 的 confirmation，所以常見長度是 32
                    if (msgid == MSG_ID_HEARTBEAT && plen >= 7) {
                        int mavType = buf[payloadOffset + 4] & 0xFF;
                        int baseMode = buf[payloadOffset + 6] & 0xFF;
                        // 忽略相機自己的 heartbeat，只採用飛控/模擬飛控的狀態
                        if (mavType != MAV_TYPE_CAMERA) {
                            lastFcArmed = (baseMode & MAV_MODE_FLAG_SAFETY_ARMED) != 0;
                            listener.onFcTelemetry(lastFcArmed, lastFcAltitude);
                        }
                    } else if (msgid == MSG_ID_VFR_HUD && plen >= 12) {
                        // MAVLink 欄位依大小排序：airspeed(0) groundspeed(4) alt(8) climb(12)...
                        int bits = (buf[payloadOffset + 8] & 0xFF)
                                | ((buf[payloadOffset + 9] & 0xFF) << 8)
                                | ((buf[payloadOffset + 10] & 0xFF) << 16)
                                | ((buf[payloadOffset + 11] & 0xFF) << 24);
                        lastFcAltitude = Float.intBitsToFloat(bits);
                        listener.onFcTelemetry(lastFcArmed, lastFcAltitude);
                    } else if (msgid == MSG_ID_GLOBAL_POSITION_INT && plen >= 20) {
                        int relAltMm = (buf[payloadOffset + 16] & 0xFF)
                                | ((buf[payloadOffset + 17] & 0xFF) << 8)
                                | ((buf[payloadOffset + 18] & 0xFF) << 16)
                                | ((buf[payloadOffset + 19] & 0xFF) << 24);
                        lastFcAltitude = relAltMm / 1000.0;
                        listener.onFcTelemetry(lastFcArmed, lastFcAltitude);
                    } else if (msgid == MSG_ID_COMMAND_LONG && plen >= 32) {
                        int cmd = (buf[payloadOffset + 28] & 0xFF)
                                | ((buf[payloadOffset + 29] & 0xFF) << 8);
                        int targetComponent = buf[payloadOffset + 31] & 0xFF;
                        if (targetComponent == 0 || targetComponent == COMPID) {
                            if (cmd == CMD_IMAGE_START_CAPTURE) {
                                sendAck(out, seq++, cmd, 0);
                                listener.onStartCapture();
                            } else if (cmd == CMD_IMAGE_STOP_CAPTURE) {
                                sendAck(out, seq++, cmd, 0);
                                listener.onStopCapture();
                            } else if (cmd == CMD_REQUEST_CAPTURE_STATUS) {
                                sendAck(out, seq++, cmd, 0);
                                sendStatus(out, seq++);
                            }
                        }
                    }
                    pos += frameLen;
                }
                if (pos > 0) {
                    System.arraycopy(buf, pos, buf, 0, len - pos);
                    len -= pos;
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized void sendHeartbeat(OutputStream out, int seq) throws Exception {
        byte[] payload = new byte[9];
        // custom_mode = 0 (4 bytes)
        payload[4] = MAV_TYPE_CAMERA;
        payload[5] = MAV_AUTOPILOT_INVALID;
        payload[6] = 0; // base_mode
        payload[7] = MAV_STATE_ACTIVE;
        payload[8] = 3; // mavlink_version
        sendV1(out, seq, MSG_ID_HEARTBEAT, payload);
    }

    private synchronized void sendStatus(OutputStream out, int seq) throws Exception {
        String text = statusProvider != null ? statusProvider.getStatusText() : "CAP RUN=0";
        byte[] bytes = text.getBytes("UTF-8");
        byte[] payload = new byte[51];
        payload[0] = 6; // MAV_SEVERITY_INFO
        int copyLen = Math.min(50, bytes.length);
        System.arraycopy(bytes, 0, payload, 1, copyLen);
        sendV1(out, seq, MSG_ID_STATUSTEXT, payload);
    }

    private synchronized void sendAck(OutputStream out, int seq, int command, int result)
            throws Exception {
        byte[] payload = new byte[3];
        payload[0] = (byte) (command & 0xFF);
        payload[1] = (byte) ((command >> 8) & 0xFF);
        payload[2] = (byte) result;
        sendV1(out, seq, MSG_ID_COMMAND_ACK, payload);
    }

    private void sendV1(OutputStream out, int seq, int msgid, byte[] payload) throws Exception {
        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        pkt.write(0xFE);
        pkt.write(payload.length & 0xFF);
        pkt.write(seq & 0xFF);
        pkt.write(SYSID);
        pkt.write(COMPID);
        pkt.write(msgid & 0xFF);
        pkt.write(payload);
        int crc = 0xFFFF;
        crc = crcAccum(pkt.toByteArray(), 1, 5 + payload.length, crc);
        crc = crcAccumByte(crcExtra(msgid), crc);
        pkt.write(crc & 0xFF);
        pkt.write((crc >> 8) & 0xFF);
        out.write(pkt.toByteArray());
        out.flush();
    }

    private static int crcExtra(int msgid) {
        switch (msgid) {
            case MSG_ID_HEARTBEAT: return 50;
            case MSG_ID_COMMAND_LONG: return 152;
            case MSG_ID_COMMAND_ACK: return 143;
            case MSG_ID_STATUSTEXT: return 83;
            default: return 0;
        }
    }

    private static int crcAccum(byte[] data, int offset, int length, int crc) {
        for (int i = offset; i < offset + length; i++) {
            crc = crcAccumByte(data[i], crc);
        }
        return crc;
    }

    private static int crcAccumByte(int b, int crc) {
        int tmp = (b & 0xFF) ^ (crc & 0xFF);
        tmp ^= (tmp << 4) & 0xFF;
        crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF;
        return crc;
    }
}
