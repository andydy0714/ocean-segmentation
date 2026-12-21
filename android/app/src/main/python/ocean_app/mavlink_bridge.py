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
    try:
        jclass("com.ocean.segmentation.SessionLog").log(context, str(message))
    except Exception:
        try:
            jclass("android.util.Log").i("OceanSegPy", str(message))
        except Exception:
            pass


def _crc_accum_byte(b, crc):
    tmp = (b ^ (crc & 0xFF)) & 0xFF
    tmp ^= (tmp << 4) & 0xFF
    crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF
    return crc


def _crc_extra(msgid):
    return {MSG_HEARTBEAT: 50, MSG_REQUEST_DATA_STREAM: 148,
            MSG_COMMAND_LONG: 152, MSG_COMMAND_ACK: 143,
            MSG_STATUSTEXT: 83}.get(msgid, 0)


def _pack_v1(seq, msgid, payload, sysid=SYSID, compid=COMPID):
    body = (bytes([len(payload), seq & 0xFF, sysid & 0xFF, compid & 0xFF,
                   msgid & 0xFF]) + bytes(payload))
    crc = 0xFFFF
    for b in body:
        crc = _crc_accum_byte(b, crc)
    crc = _crc_accum_byte(_crc_extra(msgid), crc)
    return b"\xfe" + body + bytes([crc & 0xFF, (crc >> 8) & 0xFF])


class MavlinkServer:
    def __init__(self, context, sink):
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
        with self._status_lock:
            self._status = {"running": bool(running), "pro": int(pro),
                            "cam": bool(cam), "n": int(count), "err": bool(has_error)}

    def _status_text(self):
        with self._status_lock:
            s = dict(self._status)
        return "CAP RUN=%d PRO=%d CAM=%d N=%d ERR=%d" % (
            1 if s["running"] else 0, s["pro"], 1 if s["cam"] else 0,
            s["n"], 1 if s["err"] else 0)

    def _accept_loop(self):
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
        while self.running:
            try:
                self.controller.tick()
            except Exception as e:
                _log(self.context, "flight tick error: %s" % e)
            time.sleep(0.1)

    def _send_heartbeat(self, sock, seq):
        payload = bytes([0, 0, 0, 0, MAV_TYPE_CAMERA, MAV_AUTOPILOT_INVALID,
                         0, MAV_STATE_ACTIVE, 3])
        sock.sendall(_pack_v1(seq, MSG_HEARTBEAT, payload))

    def _send_ack(self, sock, seq, command, result=0):
        payload = struct.pack("<HB", command & 0xFFFF, result & 0xFF)
        sock.sendall(_pack_v1(seq, MSG_COMMAND_ACK, payload))

    def _send_status(self, sock, seq):
        text = self._status_text().encode("utf-8")[:50]
        payload = bytes([6]) + text + bytes(50 - len(text))
        sock.sendall(_pack_v1(seq, MSG_STATUSTEXT, payload))

    def _handle_client(self, sock):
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
        # REQUEST_DATA_STREAM(66): rate=4Hz, target sys=1 comp=1, stream ALL, start=1
        payload = struct.pack("<HBBBB", 4, 1, 1, 0, 1)
        # 以 GCS 身分 sysid=255 compid=190 向飛控要求遙測串流
        pkt = _pack_v1(self.seq, MSG_REQUEST_DATA_STREAM, payload,
                       sysid=255, compid=190)
        self.seq = (self.seq + 1) & 0xFF
        self.tx.extend(pkt)

    def feed(self, data):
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
_usb_parser = None


def start_server(context, sink):
    global _server
    with _server_lock:
        if _server is not None:
            try:
                _server.stop()
            except Exception:
                pass
        _server = MavlinkServer(context, sink)
        _server.start()


def stop_server():
    global _server
    with _server_lock:
        if _server is not None:
            try:
                _server.stop()
            except Exception:
                pass
            _server = None


def publish_status(running, pro, cam, count, has_error):
    with _server_lock:
        s = _server
    if s is not None:
        s.publish_status(running, pro, cam, count, has_error)


def set_capture_running(running):
    with _server_lock:
        s = _server
    if s is not None:
        s.controller.set_running(running)


def _get_controller():
    with _server_lock:
        s = _server
    return s.controller if s is not None else None


def start_fc_tcp_client(host, port):
    """以 TCP client 連到飛控/SITL（例如模擬器的 10.0.2.2:5760）。"""
    global _fc_tcp_running, _fc_tcp_thread
    stop_fc_tcp_client()
    _fc_tcp_running = True

    def loop():
        controller = _get_controller()
        if controller is None:
            _log(None, "FC TCP client aborted: MAVLink server not started")
            return
        while _fc_tcp_running:
            sock = None
            parser = StreamMavlinkParser(controller, "tcp:%s:%s" % (host, port))
            try:
                sock = socket.create_connection((str(host), int(port)), timeout=5.0)
                sock.settimeout(0.2)
                _log(None, "FC TCP client connected %s:%s" % (host, port))
                connected = True
                while _fc_tcp_running:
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
            if _fc_tcp_running:
                time.sleep(2.0)

    _fc_tcp_thread = threading.Thread(target=loop, daemon=True)
    _fc_tcp_thread.start()


def stop_fc_tcp_client():
    global _fc_tcp_running
    _fc_tcp_running = False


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
    global _usb_parser
    if _usb_parser is None:
        return ""
    try:
        return _usb_parser.take_tx().hex()
    except Exception:
        return ""
