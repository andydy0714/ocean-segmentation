"""OceanSeg Python MAVLink TCP server。

以純 Python socket + struct 實作 MAVLink v1/v2 最小子集：
- 接收飛控/模擬飛控的 HEARTBEAT、VFR_HUD、GLOBAL_POSITION_INT，交給 FlightController
- 接收地面站 COMMAND_LONG:
  2000 MAV_CMD_IMAGE_START_CAPTURE、2001 STOP_CAPTURE、31000 查狀態
- 回 COMMAND_ACK、定期 HEARTBEAT (MAV_TYPE_CAMERA) 與 STATUSTEXT 狀態
"""

import socket
import struct
import threading
import time

from java import jclass

from ocean_app import settings
from ocean_app.flight_controller import FlightController

PORT = 5760
SYSID = 1
COMPID = 100  # MAV_COMP_ID_CAMERA

MSG_HEARTBEAT = 0
MSG_GLOBAL_POSITION_INT = 33
MSG_REQUEST_DATA_STREAM = 66
MSG_VFR_HUD = 74
MSG_COMMAND_LONG = 76
MSG_COMMAND_ACK = 77
MSG_STATUSTEXT = 253

CMD_IMAGE_START_CAPTURE = 2000
CMD_IMAGE_STOP_CAPTURE = 2001
CMD_REQUEST_CAPTURE_STATUS = 31000

MAV_TYPE_CAMERA = 30
MAV_AUTOPILOT_INVALID = 8
MAV_STATE_ACTIVE = 4
MAV_MODE_FLAG_SAFETY_ARMED = 0x80


def _log(context, message):
    """寫入 SessionLog 或 logcat，供 MAVLink/飛控除錯使用。"""
    try:
        jclass("com.ocean.segmentation.SessionLog").log(context, str(message))
    except Exception:
        try:
            jclass("android.util.Log").i("OceanSegPy", str(message))
        except Exception:
            pass


def _crc_accum_byte(b, crc):
    """計算 MAVLink X.25 CRC 的單一位元組累加。"""
    tmp = (b ^ (crc & 0xFF)) & 0xFF
    tmp ^= (tmp << 4) & 0xFF
    crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF
    return crc


def _crc_extra(msgid):
    """查詢各 MAVLink 訊息 ID 對應的 CRC_EXTRA 值。"""
    return {MSG_HEARTBEAT: 50, MSG_REQUEST_DATA_STREAM: 148,
            MSG_COMMAND_LONG: 152, MSG_COMMAND_ACK: 143,
            MSG_STATUSTEXT: 83}.get(msgid, 0)


def _pack_v1(seq, msgid, payload, sysid=SYSID, compid=COMPID):
    """打包 MAVLink v1 封包（標頭、payload、CRC）並可指定 sysid/compid。"""
    body = (bytes([len(payload), seq & 0xFF, sysid & 0xFF, compid & 0xFF,
                   msgid & 0xFF]) + bytes(payload))
    crc = 0xFFFF
    for b in body:
        crc = _crc_accum_byte(b, crc)
    crc = _crc_accum_byte(_crc_extra(msgid), crc)
    return b"\xfe" + body + bytes([crc & 0xFF, (crc >> 8) & 0xFF])


class MavlinkServer:
    """手機端 MAVLink TCP server：接受地面站/模擬飛控連線並回報狀態。"""
    def __init__(self, context, sink):
        """初始化 server、飛控控制器、client 集合與狀態快取。"""
        self.context = context
        self.sink = sink
        self.controller = FlightController(context, sink)
        self.running = False
        self.server_socket = None
        self._threads = []
        self._clients = set()
        self._clients_lock = threading.Lock()
        self._status_lock = threading.Lock()
        self._status = {"running": False, "pro": 0, "cam": False, "n": 0, "err": False}

    def start(self):
        """啟動 Python MAVLink TCP 5760 server 與飛控 tick 執行緒。"""
        self.running = True
        try:
            ss = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            ss.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            ss.bind(("0.0.0.0", PORT))
            ss.listen(5)
            ss.settimeout(0.5)
            self.server_socket = ss
            _log(self.context, "MAVLink TCP listening on %d (Python)" % PORT)
        except Exception as e:
            _log(self.context, "MAVLink Python server failed: %s" % e)
            self.running = False
            return
        t = threading.Thread(target=self._accept_loop, daemon=True)
        t.start()
        self._threads.append(t)
        t2 = threading.Thread(target=self._tick_loop, daemon=True)
        t2.start()
        self._threads.append(t2)

    def stop(self):
        """停止 MAVLink server 並關閉所有 client 連線。"""
        self.running = False
        try:
            if self.server_socket is not None:
                self.server_socket.close()
        except Exception:
            pass
        with self._clients_lock:
            for c in list(self._clients):
                try:
                    c.close()
                except Exception:
                    pass
            self._clients.clear()

    def publish_status(self, running, pro, cam, count, has_error):
        """更新要回報給地面站的拍照狀態（RUN/PRO/CAM/N/ERR）。"""
        with self._status_lock:
            self._status = {"running": bool(running), "pro": int(pro),
                            "cam": bool(cam), "n": int(count), "err": bool(has_error)}

    def _status_text(self):
        """產生固定格式的 STATUSTEXT 狀態字串（<=50 bytes）。"""
        with self._status_lock:
            s = dict(self._status)
        return "CAP RUN=%d PRO=%d CAM=%d N=%d ERR=%d" % (
            1 if s["running"] else 0, s["pro"], 1 if s["cam"] else 0,
            s["n"], 1 if s["err"] else 0)

    def _accept_loop(self):
        """持續 accept MAVLink client 並為每個 client 建立處理執行緒。"""
        while self.running and self.server_socket is not None:
            try:
                client, _addr = self.server_socket.accept()
            except socket.timeout:
                continue
            except Exception:
                if not self.running:
                    break
                continue
            with self._clients_lock:
                self._clients.add(client)
            t = threading.Thread(target=self._handle_client, args=(client,), daemon=True)
            t.start()

    def _tick_loop(self):
        """固定間隔呼叫 FlightController.tick 執行飛控計時與逾時判斷。"""
        while self.running:
            try:
                self.controller.tick()
            except Exception as e:
                _log(self.context, "flight tick error: %s" % e)
            time.sleep(0.1)

    def _send_heartbeat(self, sock, seq):
        """送出 MAV_TYPE_CAMERA 的 MAVLink v1 HEARTBEAT。"""
        payload = bytes([0, 0, 0, 0, MAV_TYPE_CAMERA, MAV_AUTOPILOT_INVALID,
                         0, MAV_STATE_ACTIVE, 3])
        sock.sendall(_pack_v1(seq, MSG_HEARTBEAT, payload))

    def _send_ack(self, sock, seq, command, result=0):
        """送出 COMMAND_ACK 回覆地面站命令結果。"""
        payload = struct.pack("<HB", command & 0xFFFF, result & 0xFF)
        sock.sendall(_pack_v1(seq, MSG_COMMAND_ACK, payload))

    def _send_status(self, sock, seq):
        """以 STATUSTEXT 送出目前拍照狀態字串。"""
        text = self._status_text().encode("utf-8")[:50]
        payload = bytes([6]) + text + bytes(50 - len(text))
        sock.sendall(_pack_v1(seq, MSG_STATUSTEXT, payload))

    def _handle_client(self, sock):
        """處理單一 TCP client：解析 MAVLink v1/v2 命令、遙測與狀態查詢。"""
        seq = 0
        last_hb = 0.0
        last_status = 0.0
        buf = bytearray()
        last_armed = False
        last_alt = 0.0
        try:
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            sock.settimeout(0.2)
            while self.running:
                now = time.monotonic()
                if now - last_hb >= 1.0:
                    self._send_heartbeat(sock, seq)
                    seq = (seq + 1) & 0xFF
                    last_hb = now
                if now - last_status >= 1.0:
                    self._send_status(sock, seq)
                    seq = (seq + 1) & 0xFF
                    last_status = now
                try:
                    data = sock.recv(4096)
                except socket.timeout:
                    continue
                if not data:
                    break
                buf.extend(data)
                pos = 0
                while pos < len(buf):
                    magic = buf[pos]
                    if magic == 0xFE:
                        if len(buf) - pos < 2:
                            break
                        plen = buf[pos + 1]
                        frame_len = 8 + plen
                        if len(buf) - pos < frame_len:
                            break
                        msgid = buf[pos + 5]
                        payload_off = pos + 6
                    elif magic == 0xFD:
                        if len(buf) - pos < 10:
                            break
                        plen = buf[pos + 1]
                        incompat = buf[pos + 2]
                        sig_len = 13 if (incompat & 0x01) else 0
                        frame_len = 12 + plen + sig_len
                        if len(buf) - pos < frame_len:
                            break
                        msgid = (buf[pos + 7] | (buf[pos + 8] << 8)
                                 | (buf[pos + 9] << 16))
                        payload_off = pos + 10
                    else:
                        pos += 1
                        continue

                    if msgid == MSG_HEARTBEAT and plen >= 7:
                        mav_type = buf[payload_off + 4]
                        base_mode = buf[payload_off + 6]
                        if mav_type != MAV_TYPE_CAMERA:
                            last_armed = bool(base_mode & MAV_MODE_FLAG_SAFETY_ARMED)
                            self.controller.on_telemetry(last_armed, last_alt)
                    elif msgid == MSG_VFR_HUD and plen >= 12:
                        # 真飛控的 VFR_HUD.alt 是海拔高度(AMSL)，不能拿來判斷起降；
                        # 只用 GLOBAL_POSITION_INT.relative_alt（相對起飛點高度）
                        pass
                    elif msgid == MSG_GLOBAL_POSITION_INT and plen >= 20:
                        rel_alt = struct.unpack_from("<i", buf, payload_off + 16)[0]
                        last_alt = rel_alt / 1000.0
                        self.controller.on_telemetry(last_armed, last_alt)
                    elif msgid == MSG_COMMAND_LONG and plen >= 32:
                        cmd = struct.unpack_from("<H", buf, payload_off + 28)[0]
                        target_comp = buf[payload_off + 31]
                        if target_comp in (0, COMPID):
                            if cmd == CMD_IMAGE_START_CAPTURE:
                                self._send_ack(sock, seq, cmd)
                                seq = (seq + 1) & 0xFF
                                try:
                                    self.sink.onCaptureStart("MAVLink START")
                                except Exception as e:
                                    _log(self.context, "start callback failed: %s" % e)
                            elif cmd == CMD_IMAGE_STOP_CAPTURE:
                                self._send_ack(sock, seq, cmd)
                                seq = (seq + 1) & 0xFF
                                try:
                                    self.sink.onCaptureStop("MAVLink STOP")
                                except Exception as e:
                                    _log(self.context, "stop callback failed: %s" % e)
                            elif cmd == CMD_REQUEST_CAPTURE_STATUS:
                                self._send_ack(sock, seq, cmd)
                                seq = (seq + 1) & 0xFF
                                self._send_status(sock, seq)
                                seq = (seq + 1) & 0xFF
                    pos += frame_len
                if pos > 0:
                    del buf[:pos]
        except Exception:
            pass
        finally:
            with self._clients_lock:
                self._clients.discard(sock)
            try:
                sock.close()
            except Exception:
                pass


class StreamMavlinkParser:
    """Stream transport（USB serial / TCP client）的 MAVLink 解析與送資料佇列。"""

    def __init__(self, controller, source_name):
        """初始化 server、飛控控制器、client 集合與狀態快取。"""
        self.controller = controller
        self.source_name = source_name
        self.lock = threading.RLock()
        self.buf = bytearray()
        self.last_armed = False
        self.last_alt = 0.0
        self.seq = 0
        self.requested_stream = False
        self.heartbeat_seen = False
        self.tx = bytearray()

    def _queue_request_stream(self):
        """排入 REQUEST_DATA_STREAM 封包要求飛控以 4Hz 傳送所有遙測。"""
        # REQUEST_DATA_STREAM(66): rate=4Hz, target sys=1 comp=1, stream ALL, start=1
        payload = struct.pack("<HBBBB", 4, 1, 1, 0, 1)
        # 以 GCS 身分 sysid=255 compid=190 向飛控要求遙測串流
        pkt = _pack_v1(self.seq, MSG_REQUEST_DATA_STREAM, payload,
                       sysid=255, compid=190)
        self.seq = (self.seq + 1) & 0xFF
        self.tx.extend(pkt)

    def feed(self, data):
        """餵入位元組資料，解析 MAVLink 封包並更新飛控狀態/送出必要回應。"""
        if not data:
            return
        with self.lock:
            self.buf.extend(data)
            pos = 0
            buf = self.buf
            while pos < len(buf):
                magic = buf[pos]
                if magic == 0xFE:
                    if len(buf) - pos < 2:
                        break
                    plen = buf[pos + 1]
                    frame_len = 8 + plen
                    if len(buf) - pos < frame_len:
                        break
                    msgid = buf[pos + 5]
                    payload_off = pos + 6
                elif magic == 0xFD:
                    if len(buf) - pos < 10:
                        break
                    plen = buf[pos + 1]
                    incompat = buf[pos + 2]
                    sig_len = 13 if (incompat & 0x01) else 0
                    frame_len = 12 + plen + sig_len
                    if len(buf) - pos < frame_len:
                        break
                    msgid = (buf[pos + 7] | (buf[pos + 8] << 8)
                             | (buf[pos + 9] << 16))
                    payload_off = pos + 10
                else:
                    pos += 1
                    continue

                if msgid == MSG_HEARTBEAT and plen >= 7:
                    mav_type = buf[payload_off + 4]
                    base_mode = buf[payload_off + 6]
                    if mav_type != MAV_TYPE_CAMERA:
                        # 飛控 component id 通常是 1，不是相機 100
                        self.last_armed = bool(base_mode & MAV_MODE_FLAG_SAFETY_ARMED)
                        if not self.heartbeat_seen:
                            self.heartbeat_seen = True
                            _log(None, "%s FC heartbeat received type=%d armed=%s"
                                 % (self.source_name, mav_type, self.last_armed))
                        self.controller.on_telemetry(self.last_armed, self.last_alt)
                        if not self.requested_stream:
                            self.requested_stream = True
                            self._queue_request_stream()
                elif msgid == MSG_VFR_HUD and plen >= 12:
                    # VFR_HUD.alt 是 AMSL 海拔；起飛/降落只看 GLOBAL_POSITION_INT.relative_alt
                    pass
                elif msgid == MSG_GLOBAL_POSITION_INT and plen >= 20:
                    rel_alt = struct.unpack_from("<i", buf, payload_off + 16)[0]
                    self.last_alt = rel_alt / 1000.0
                    self.controller.on_telemetry(self.last_armed, self.last_alt)
                pos += frame_len
            if pos > 0:
                del buf[:pos]

    def take_tx(self):
        """取出並清空目前待送出的 MAVLink 位元組（USB/TCP 共用）。"""
        with self.lock:
            if not self.tx:
                return b""
            data = bytes(self.tx)
            self.tx.clear()
            return data


_server = None
_server_lock = threading.Lock()
_fc_tcp_running = False
_fc_tcp_thread = None
_fc_tcp_target = None
_fc_tcp_gen = 0
_usb_parser = None


def start_server(context, sink):
    """Java 呼叫入口：建立並啟動全域 MAVLink server（已啟動時不重複啟動）。"""
    global _server
    with _server_lock:
        if _server is not None and _server.running:
            _log(context, "MAVLink server already running; skip duplicate start")
            return
        if _server is not None:
            try:
                _server.stop()
            except Exception:
                pass
        _server = MavlinkServer(context, sink)
        _server.start()


def stop_server():
    """Java 呼叫入口：停止並清除全域 MAVLink server。"""
    global _server
    with _server_lock:
        if _server is not None:
            try:
                _server.stop()
            except Exception:
                pass
            _server = None


def publish_status(running, pro, cam, count, has_error):
    """更新要回報給地面站的拍照狀態（RUN/PRO/CAM/N/ERR）。"""
    with _server_lock:
        s = _server
    if s is not None:
        s.publish_status(running, pro, cam, count, has_error)


def set_capture_running(running):
    """同步拍照執行狀態給 Python FlightController。"""
    with _server_lock:
        s = _server
    if s is not None:
        s.controller.set_running(running)


def _get_controller():
    """取得目前 server 使用的 FlightController（尚未啟動時回傳 None）。"""
    with _server_lock:
        s = _server
    return s.controller if s is not None else None


def fc_heartbeat_active():
    """Java 查詢用：目前是否持續收到飛控心跳/遙測，用於保持螢幕常亮。"""
    controller = _get_controller()
    if controller is None:
        return False
    try:
        return bool(controller.heartbeat_active())
    except Exception:
        return False


def fc_capture_watchdog_needed():
    """Java 查詢用：飛控已解鎖且起飛延遲已到，拍照 watchdog 應確保正在拍照。"""
    controller = _get_controller()
    if controller is None:
        return False
    try:
        return bool(controller.capture_watchdog_needed())
    except Exception:
        return False


def start_fc_tcp_client(host, port):
    """以 TCP client 連到飛控/SITL（例如模擬器的 10.0.2.2:5760）。"""
    global _fc_tcp_running, _fc_tcp_thread, _fc_tcp_target, _fc_tcp_gen
    target = (str(host), int(port))
    if (_fc_tcp_running and _fc_tcp_thread is not None
            and _fc_tcp_thread.is_alive() and _fc_tcp_target == target):
        _log(None, "FC TCP client already running for %s:%s; skip duplicate" % target)
        return
    stop_fc_tcp_client()
    _fc_tcp_target = target
    _fc_tcp_running = True
    _fc_tcp_gen += 1
    my_gen = _fc_tcp_gen

    def loop():
        """TCP client 背景執行緒：連線飛控、讀取 MAVLink、送出要求封包並自動重連。"""
        controller = _get_controller()
        if controller is None:
            _log(None, "FC TCP client aborted: MAVLink server not started")
            return
        while _fc_tcp_running and my_gen == _fc_tcp_gen:
            sock = None
            parser = StreamMavlinkParser(controller, "tcp:%s:%s" % (host, port))
            try:
                sock = socket.create_connection((str(host), int(port)), timeout=5.0)
                sock.settimeout(0.2)
                _log(None, "FC TCP client connected %s:%s" % (host, port))
                connected = True
                while _fc_tcp_running and my_gen == _fc_tcp_gen:
                    with parser.lock:
                        tx = parser.take_tx()
                    if tx:
                        sock.sendall(tx)
                    try:
                        data = sock.recv(4096)
                    except socket.timeout:
                        continue
                    if not data:
                        break
                    parser.feed(data)
            except Exception as e:
                _log(None, "FC TCP client exception: %s" % e)
            finally:
                try:
                    if sock is not None:
                        sock.close()
                except Exception:
                    pass
            # 2 秒後重試連線（若已停止或已被新的 client 取代就不重試）
            if _fc_tcp_running and my_gen == _fc_tcp_gen:
                time.sleep(2.0)

    _fc_tcp_thread = threading.Thread(target=loop, daemon=True)
    _fc_tcp_thread.start()


def stop_fc_tcp_client():
    """停止 TCP client 飛控連線執行緒。"""
    global _fc_tcp_running, _fc_tcp_gen
    _fc_tcp_running = False
    _fc_tcp_gen += 1


def usb_feed_hex(hexstr):
    """Java USB Host serial 讀到的 bytes（hex）餵給 USB parser。"""
    global _usb_parser
    controller = _get_controller()
    if controller is None:
        return
    if _usb_parser is None:
        _usb_parser = StreamMavlinkParser(controller, "usb-serial")
    try:
        data = bytes.fromhex(str(hexstr))
    except Exception:
        return
    _usb_parser.feed(data)


def usb_take_tx_hex():
    """取出 Python 要經 USB serial 送出的封包並轉成 hex。"""
    global _usb_parser
    if _usb_parser is None:
        return ""
    try:
        return _usb_parser.take_tx().hex()
    except Exception:
        return ""
