"""手機端 MAVLink TCP server：接受地面站連線、轉發命令並回報狀態。"""

import socket
import struct
import threading
import time

from ocean_app.command_handler import CommandHandler
from ocean_app.mavlink_codec import (
    COMPID,
    MAV_AUTOPILOT_INVALID,
    MAV_MODE_FLAG_SAFETY_ARMED,
    MAV_STATE_ACTIVE,
    MAV_TYPE_CAMERA,
    MSG_COMMAND_ACK,
    MSG_COMMAND_LONG,
    MSG_GLOBAL_POSITION_INT,
    MSG_HEARTBEAT,
    MSG_STATUSTEXT,
    MSG_VFR_HUD,
    PORT,
    SYSID,
    magic_valid,
    pack_v1,
    parse_frame,
)


class MavlinkServer:
    """手機端 MAVLink TCP server：接受地面站/模擬飛控連線並回報狀態。"""

    def __init__(self, context, sink, controller, logger=None, port=PORT):
        """初始化 server、飛控控制器、client 集合與狀態快取。"""
        self.context = context
        self.sink = sink
        self.controller = controller
        self.logger = logger
        self.port = port
        self.running = False
        self.server_socket = None
        self._threads = []
        self._clients = set()
        self._clients_lock = threading.Lock()
        self._status_lock = threading.Lock()
        self._status = {"running": False, "pro": 0, "cam": False, "n": 0, "err": False}
        self.command_handler = CommandHandler(
            sink, status_provider=self._status_text, logger=logger)

    def _log(self, message):
        """呼叫注入的 logger（沒有設定時忽略）。"""
        if callable(self.logger):
            try:
                self.logger(message)
            except Exception:
                pass

    def start(self):
        """啟動 Python MAVLink TCP server 與飛控 tick 執行緒。"""
        self.running = True
        try:
            ss = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            ss.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            ss.bind(("0.0.0.0", self.port))
            ss.listen(5)
            ss.settimeout(0.5)
            self.server_socket = ss
            self._log("MAVLink TCP listening on %d (Python)" % self.port)
        except Exception as e:
            self._log("MAVLink Python server failed: %s" % e)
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

    def status_text(self):
        """提供給 Stream parser 與命令處理器查詢目前狀態文字。"""
        return self._status_text()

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
                self._log("flight tick error: %s" % e)
            time.sleep(0.1)

    def _send_heartbeat(self, sock, seq):
        """送出 MAV_TYPE_CAMERA 的 MAVLink v1 HEARTBEAT。"""
        payload = bytes([0, 0, 0, 0, MAV_TYPE_CAMERA, MAV_AUTOPILOT_INVALID,
                         0, MAV_STATE_ACTIVE, 3])
        sock.sendall(pack_v1(seq, MSG_HEARTBEAT, payload))

    def _send_ack(self, sock, seq, command, result=0):
        """送出 COMMAND_ACK 回覆地面站命令結果並回傳下一個 seq。"""
        payload = struct.pack("<HB", command & 0xFFFF, result & 0xFF)
        sock.sendall(pack_v1(seq, MSG_COMMAND_ACK, payload))
        return (seq + 1) & 0xFF

    def _send_status(self, sock, seq):
        """以 STATUSTEXT 送出目前拍照狀態字串並回傳下一個 seq。"""
        text = self._status_text().encode("utf-8")[:50]
        payload = bytes([6]) + text + bytes(50 - len(text))
        sock.sendall(pack_v1(seq, MSG_STATUSTEXT, payload))
        return (seq + 1) & 0xFF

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
                    seq = self._send_status(sock, seq)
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
                    if not magic_valid(buf[pos]):
                        pos += 1
                        continue
                    frame = parse_frame(buf, pos)
                    if frame is None:
                        break
                    frame_len, msgid, payload_off = frame
                    plen = buf[pos + 1]
                    payload = buf[payload_off:payload_off + plen]

                    if msgid == MSG_HEARTBEAT and plen >= 7:
                        mav_type = payload[4]
                        base_mode = payload[6]
                        if mav_type != MAV_TYPE_CAMERA:
                            last_armed = bool(base_mode & MAV_MODE_FLAG_SAFETY_ARMED)
                            self.controller.on_telemetry(last_armed, last_alt)
                    elif msgid == MSG_VFR_HUD and plen >= 12:
                        # 真飛控的 VFR_HUD.alt 是海拔高度(AMSL)，不能拿來判斷起降；
                        # 只用 GLOBAL_POSITION_INT.relative_alt（相對起飛點高度）
                        pass
                    elif msgid == MSG_GLOBAL_POSITION_INT and plen >= 20:
                        rel_alt = struct.unpack_from("<i", payload, 16)[0]
                        last_alt = rel_alt / 1000.0
                        self.controller.on_telemetry(last_armed, last_alt)
                    elif msgid == MSG_COMMAND_LONG and plen >= 32:
                        def send_ack(cmd, result=0):
                            nonlocal seq
                            seq = self._send_ack(sock, seq, cmd, result)

                        def send_status():
                            nonlocal seq
                            seq = self._send_status(sock, seq)

                        self.command_handler.handle_command_long(
                            payload, send_ack, send_status)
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
