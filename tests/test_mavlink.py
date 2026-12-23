# -*- coding: utf-8 -*-
"""MAVLink codec / StreamMavlinkParser / CommandHandler / MavlinkServer 單元測試。"""

import pathlib
import socket
import struct
import sys
import time
import unittest

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "android" / "app" / "src" / "main" / "python"))

from ocean_app.command_handler import CommandHandler  # noqa: E402
from ocean_app.mavlink_codec import (  # noqa: E402
    CMD_IMAGE_START_CAPTURE,
    CMD_IMAGE_STOP_CAPTURE,
    CMD_REQUEST_CAPTURE_STATUS,
    COMPID,
    MSG_COMMAND_ACK,
    MSG_GLOBAL_POSITION_INT,
    MSG_HEARTBEAT,
    MSG_STATUSTEXT,
    pack_v1,
    parse_frame,
)
from ocean_app.mavlink_server import MavlinkServer  # noqa: E402
from ocean_app.mavlink_stream import StreamMavlinkParser  # noqa: E402


class FakeController:
    """記錄 on_telemetry / tick 呼叫。"""

    def __init__(self):
        self.telemetry = []
        self.ticks = 0

    def on_telemetry(self, armed, altitude):
        self.telemetry.append((armed, altitude))

    def tick(self):
        self.ticks += 1


class FakeSink:
    """記錄 start/stop 命令。"""

    def __init__(self):
        self.events = []

    def onCaptureStart(self, reason):
        self.events.append(("start", reason))

    def onCaptureStop(self, reason):
        self.events.append(("stop", reason))


def heartbeat_payload(armed=False, mav_type=2):
    """建立 9-byte MAVLink v1 HEARTBEAT payload。"""
    base_mode = 0x80 if armed else 0
    return bytes([0, 0, 0, 0, mav_type, 3, base_mode, 4, 3])


def global_position_payload(rel_alt_m):
    """建立含指定相對高度的 GLOBAL_POSITION_INT payload。"""
    return struct.pack("<Iiiii", 0, 0, 0, 0, int(rel_alt_m * 1000)) + bytes(8)


def command_long_payload(cmd, target_component=COMPID, target_system=1):
    """建立 COMMAND_LONG payload。"""
    return struct.pack("<7fHBB", 0, 0, 0, 0, 0, 0, 0, cmd,
                       target_system, target_component)


def iter_frames(data):
    """解析位元組串中所有 MAVLink frame，回傳 (msgid, payload)。"""
    out = []
    pos = 0
    while pos < len(data):
        if data[pos] not in (0xFE, 0xFD):
            pos += 1
            continue
        frame = parse_frame(data, pos)
        if frame is None:
            break
        frame_len, msgid, payload_off = frame
        plen = data[pos + 1]
        out.append((msgid, data[payload_off:payload_off + plen]))
        pos += frame_len
    return out


class MavlinkCodecTest(unittest.TestCase):

    def test_pack_v1_parse_frame_roundtrip(self):
        payload = heartbeat_payload(armed=True)
        pkt = pack_v1(7, MSG_HEARTBEAT, payload, sysid=1, compid=100)
        self.assertEqual(pkt[0], 0xFE)
        frame = parse_frame(pkt, 0)
        self.assertIsNotNone(frame)
        frame_len, msgid, payload_off = frame
        self.assertEqual(frame_len, len(pkt))
        self.assertEqual(msgid, MSG_HEARTBEAT)
        self.assertEqual(pkt[payload_off:payload_off + len(payload)], payload)

    def test_parse_frame_incomplete_returns_none(self):
        pkt = pack_v1(0, MSG_HEARTBEAT, heartbeat_payload())
        self.assertIsNone(parse_frame(pkt[:-1], 0))


class StreamParserTest(unittest.TestCase):

    def setUp(self):
        self.ctrl = FakeController()
        self.sink = FakeSink()
        self.logs = []
        self.parser = StreamMavlinkParser(
            self.ctrl, "unit-test", sink=self.sink,
            status_provider=lambda: "CAP RUN=1 PRO=2 CAM=1 N=3 ERR=0",
            logger=self.logs.append,
        )

    def test_telemetry_and_request_stream_ack(self):
        self.parser.feed(pack_v1(0, MSG_HEARTBEAT, heartbeat_payload(armed=True)))
        self.assertEqual(self.ctrl.telemetry[-1], (True, 0.0))
        tx = self.parser.take_tx()
        frames = iter_frames(tx)
        self.assertEqual(len(frames), 1)
        self.assertEqual(frames[0][0], 66)  # REQUEST_DATA_STREAM
        self.parser.feed(pack_v1(1, MSG_GLOBAL_POSITION_INT,
                                 global_position_payload(2.5)))
        self.assertEqual(self.ctrl.telemetry[-1], (True, 2.5))
        self.assertEqual(len(self.logs), 1)

    def test_stream_command_long_start_stop_status(self):
        self.parser.feed(pack_v1(2, 76, command_long_payload(CMD_IMAGE_START_CAPTURE)))
        self.assertEqual(self.sink.events[-1][0], "start")
        frames = iter_frames(self.parser.take_tx())
        self.assertEqual(frames[-1][0], MSG_COMMAND_ACK)
        self.assertEqual(struct.unpack_from("<H", frames[-1][1], 0)[0],
                         CMD_IMAGE_START_CAPTURE)

        self.parser.feed(pack_v1(3, 76, command_long_payload(CMD_IMAGE_STOP_CAPTURE)))
        self.assertEqual(self.sink.events[-1][0], "stop")
        frames = iter_frames(self.parser.take_tx())
        self.assertEqual(frames[-1][0], MSG_COMMAND_ACK)

        self.parser.feed(pack_v1(4, 76, command_long_payload(CMD_REQUEST_CAPTURE_STATUS)))
        frames = iter_frames(self.parser.take_tx())
        self.assertEqual([f[0] for f in frames], [MSG_COMMAND_ACK, MSG_STATUSTEXT])
        self.assertIn(b"CAP RUN=1", frames[-1][1])

    def test_stream_ignores_command_for_other_component(self):
        self.parser.feed(pack_v1(5, 76,
                                 command_long_payload(CMD_IMAGE_START_CAPTURE,
                                                      target_component=42)))
        self.assertEqual(self.sink.events, [])
        self.assertEqual(self.parser.take_tx(), b"")


class CommandHandlerTest(unittest.TestCase):

    def test_handler_callbacks(self):
        sink = FakeSink()
        acks = []
        statuses = []
        handler = CommandHandler(sink, status_provider=lambda: "STATUS")
        handler.handle_command_long(command_long_payload(CMD_IMAGE_START_CAPTURE),
                                    acks.append, lambda: statuses.append("status"))
        self.assertEqual(acks, [CMD_IMAGE_START_CAPTURE])
        self.assertEqual(sink.events[-1][0], "start")
        handler.handle_command_long(command_long_payload(CMD_REQUEST_CAPTURE_STATUS),
                                    acks.append, lambda: statuses.append("status"))
        self.assertEqual(len(statuses), 1)


class MavlinkServerTest(unittest.TestCase):

    def test_server_accepts_command_and_sends_ack(self):
        ctrl = FakeController()
        sink = FakeSink()
        logs = []
        # 找一個空閒埠避免與 Docker SITL 的 5760 衝突
        probe = socket.socket()
        probe.bind(("127.0.0.1", 0))
        port = probe.getsockname()[1]
        probe.close()
        server = MavlinkServer(None, sink, ctrl, logger=logs.append, port=port)
        server.publish_status(True, 2, True, 5, False)
        server.start()
        self.assertTrue(server.running)
        try:
            sock = socket.create_connection(("127.0.0.1", port), timeout=3)
            sock.settimeout(1.5)
            sock.sendall(pack_v1(1, 76, command_long_payload(CMD_IMAGE_START_CAPTURE)))
            data = b""
            deadline = time.time() + 3
            while time.time() < deadline:
                try:
                    chunk = sock.recv(4096)
                except socket.timeout:
                    continue
                if not chunk:
                    break
                data += chunk
                frames = iter_frames(data)
                if any(f[0] == MSG_COMMAND_ACK for f in frames):
                    break
            sock.close()
            frames = iter_frames(data)
            self.assertTrue(any(f[0] == MSG_COMMAND_ACK for f in frames))
            self.assertEqual(sink.events[-1][0], "start")
        finally:
            server.stop()


if __name__ == "__main__":
    unittest.main()
