"""Stream 傳輸（USB serial / TCP client）的 MAVLink 解析與送資料佇列。"""

import struct
import threading

from ocean_app.command_handler import CommandHandler
from ocean_app.mavlink_codec import (
    MAV_MODE_FLAG_SAFETY_ARMED,
    MAV_TYPE_CAMERA,
    MSG_COMMAND_ACK,
    MSG_COMMAND_LONG,
    MSG_GLOBAL_POSITION_INT,
    MSG_HEARTBEAT,
    MSG_REQUEST_DATA_STREAM,
    MSG_STATUSTEXT,
    MSG_VFR_HUD,
    SYSID,
    COMPID,
    magic_valid,
    pack_v1,
    parse_frame,
)


class StreamMavlinkParser:
    """Stream transport（USB serial / TCP client）的 MAVLink 解析與送資料佇列。"""

    def __init__(self, controller, source_name, sink=None, status_provider=None,
                 logger=None):
        """初始化解析器、控制器、命令處理器與 TX 佇列。"""
        self.controller = controller
        self.source_name = source_name
        self.sink = sink
        self.status_provider = status_provider
        self.logger = logger
        self.lock = threading.RLock()
        self.buf = bytearray()
        self.last_armed = False
        self.last_alt = 0.0
        self.seq = 0
        self.requested_stream = False
        self.heartbeat_seen = False
        self.tx = bytearray()
        self.command_handler = CommandHandler(
            sink, status_provider=status_provider, logger=logger)

    def _log(self, message):
        """呼叫注入的 logger（沒有設定時忽略）。"""
        if callable(self.logger):
            try:
                self.logger(message)
            except Exception:
                pass

    def _queue_request_stream(self):
        """排入 REQUEST_DATA_STREAM 封包要求飛控以 4Hz 傳送所有遙測。"""
        # REQUEST_DATA_STREAM(66): rate=4Hz, target sys=1 comp=1, stream ALL, start=1
        payload = struct.pack("<HBBBB", 4, 1, 1, 0, 1)
        # 以 GCS 身分 sysid=255 compid=190 向飛控要求遙測串流
        pkt = pack_v1(self.seq, MSG_REQUEST_DATA_STREAM, payload,
                      sysid=255, compid=190)
        self.seq = (self.seq + 1) & 0xFF
        self.tx.extend(pkt)

    def _send_ack(self, cmd, result=0):
        """將 COMMAND_ACK 排入 TX 佇列。"""
        payload = struct.pack("<HB", cmd & 0xFFFF, result & 0xFF)
        self.tx.extend(pack_v1(self.seq, MSG_COMMAND_ACK, payload,
                               sysid=SYSID, compid=COMPID))
        self.seq = (self.seq + 1) & 0xFF

    def _send_status(self):
        """以 STATUSTEXT 將目前拍照狀態排入 TX 佇列。"""
        text = ""
        if callable(self.status_provider):
            try:
                text = str(self.status_provider() or "")
            except Exception:
                text = ""
        encoded = text.encode("utf-8")[:50]
        payload = bytes([6]) + encoded + bytes(50 - len(encoded))
        self.tx.extend(pack_v1(self.seq, MSG_STATUSTEXT, payload,
                               sysid=SYSID, compid=COMPID))
        self.seq = (self.seq + 1) & 0xFF

    def feed(self, data):
        """餵入位元組資料，解析 MAVLink 封包並更新飛控狀態/送出必要回應。"""
        if not data:
            return
        with self.lock:
            self.buf.extend(data)
            pos = 0
            buf = self.buf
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
                        # 飛控 component id 通常是 1，不是相機 100
                        self.last_armed = bool(base_mode & MAV_MODE_FLAG_SAFETY_ARMED)
                        if not self.heartbeat_seen:
                            self.heartbeat_seen = True
                            self._log("%s FC heartbeat received type=%d armed=%s"
                                      % (self.source_name, mav_type, self.last_armed))
                        self.controller.on_telemetry(self.last_armed, self.last_alt)
                        if not self.requested_stream:
                            self.requested_stream = True
                            self._queue_request_stream()
                elif msgid == MSG_VFR_HUD and plen >= 12:
                    # VFR_HUD.alt 是 AMSL 海拔；起飛/降落只看 GLOBAL_POSITION_INT.relative_alt
                    pass
                elif msgid == MSG_GLOBAL_POSITION_INT and plen >= 20:
                    rel_alt = struct.unpack_from("<i", payload, 16)[0]
                    self.last_alt = rel_alt / 1000.0
                    self.controller.on_telemetry(self.last_armed, self.last_alt)
                elif msgid == MSG_COMMAND_LONG and self.sink is not None:
                    self.command_handler.handle_command_long(
                        payload, self._send_ack, self._send_status)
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
