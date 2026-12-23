"""MAVLink COMMAND_LONG 共用命令處理（TCP server 與 USB/TCP stream 共用）。"""

import struct

from ocean_app.mavlink_codec import (
    CMD_IMAGE_START_CAPTURE,
    CMD_IMAGE_STOP_CAPTURE,
    CMD_REQUEST_CAPTURE_STATUS,
    COMPID,
)


class CommandHandler:
    """解析 COMMAND_LONG 並透過 sink 控制拍照開始/停止，回覆 ACK/狀態。"""

    def __init__(self, sink, status_provider=None, logger=None):
        """保存拍照事件 sink、狀態文字 provider 與 logger。"""
        self.sink = sink
        self.status_provider = status_provider
        self.logger = logger

    def _log(self, message):
        """呼叫注入的 logger（沒有設定時忽略）。"""
        if callable(self.logger):
            try:
                self.logger(message)
            except Exception:
                pass

    def handle_command_long(self, payload, send_ack, send_status):
        """處理 COMMAND_LONG payload；回傳 True 表示有處理。"""
        if len(payload) < 32:
            return False
        cmd = struct.unpack_from("<H", payload, 28)[0]
        target_comp = payload[31]
        if target_comp not in (0, COMPID):
            return False
        if cmd == CMD_IMAGE_START_CAPTURE:
            send_ack(cmd)
            try:
                self.sink.onCaptureStart("MAVLink START")
            except Exception as e:
                self._log("start callback failed: %s" % e)
            return True
        if cmd == CMD_IMAGE_STOP_CAPTURE:
            send_ack(cmd)
            try:
                self.sink.onCaptureStop("MAVLink STOP")
            except Exception as e:
                self._log("stop callback failed: %s" % e)
            return True
        if cmd == CMD_REQUEST_CAPTURE_STATUS:
            send_ack(cmd)
            send_status()
            return True
        return False
