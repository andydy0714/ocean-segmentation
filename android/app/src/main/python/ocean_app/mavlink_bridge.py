"""OceanSeg Python MAVLink 入口 facade。

保留給 Java PyBridge 呼叫的公開 API：
- start_server / stop_server / publish_status / set_capture_running
- start_fc_tcp_client / stop_fc_tcp_client / usb_feed_hex / usb_take_tx_hex
- fc_heartbeat_active / fc_capture_watchdog_needed

實際協定解析、TCP server、Stream parser 與命令處理已拆到：
mavlink_codec.py、mavlink_stream.py、mavlink_server.py、command_handler.py。
"""

import socket
import threading
import time

from ocean_app import settings
from ocean_app.flight_controller import FlightController
from ocean_app.log import log
from ocean_app.mavlink_codec import (
    CMD_IMAGE_START_CAPTURE,
    CMD_IMAGE_STOP_CAPTURE,
    CMD_REQUEST_CAPTURE_STATUS,
    COMPID,
    MAV_AUTOPILOT_INVALID,
    MAV_MODE_FLAG_SAFETY_ARMED,
    MAV_STATE_ACTIVE,
    MAV_TYPE_CAMERA,
    MSG_COMMAND_ACK,
    MSG_COMMAND_LONG,
    MSG_GLOBAL_POSITION_INT,
    MSG_HEARTBEAT,
    MSG_REQUEST_DATA_STREAM,
    MSG_STATUSTEXT,
    MSG_VFR_HUD,
    PORT,
    SYSID,
    pack_v1,
)
from ocean_app.mavlink_server import MavlinkServer
from ocean_app.mavlink_stream import StreamMavlinkParser

_server = None
_server_lock = threading.Lock()
_fc_tcp_running = False
_fc_tcp_thread = None
_fc_tcp_target = None
_fc_tcp_gen = 0
_usb_parser = None


def _get_server():
    """取得目前全域 MavlinkServer（尚未啟動時回傳 None）。"""
    with _server_lock:
        return _server


def start_server(context, sink):
    """Java 呼叫入口：建立並啟動全域 MAVLink server（已啟動時不重複啟動）。"""
    global _server, _usb_parser
    with _server_lock:
        if _server is not None and _server.running:
            log(context, "MAVLink server already running; skip duplicate start")
            return
        if _server is not None:
            try:
                _server.stop()
            except Exception:
                pass
        controller = FlightController(
            sink,
            delay_ms_provider=lambda: settings.get_takeoff_delay_ms(context),
            logger=lambda msg: log(context, msg),
        )
        _server = MavlinkServer(
            context, sink, controller, logger=lambda msg: log(context, msg))
        _usb_parser = None
        _server.start()


def stop_server():
    """Java 呼叫入口：停止並清除全域 MAVLink server。"""
    global _server, _usb_parser
    with _server_lock:
        if _server is not None:
            try:
                _server.stop()
            except Exception:
                pass
            _server = None
        _usb_parser = None


def publish_status(running, pro, cam, count, has_error):
    """更新要回報給地面站的拍照狀態（RUN/PRO/CAM/N/ERR）。"""
    server = _get_server()
    if server is not None:
        server.publish_status(running, pro, cam, count, has_error)


def set_capture_running(running):
    """同步拍照執行狀態給 Python FlightController。"""
    server = _get_server()
    if server is not None:
        server.controller.set_running(running)


def _get_controller():
    """取得目前 server 使用的 FlightController（尚未啟動時回傳 None）。"""
    server = _get_server()
    return server.controller if server is not None else None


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
        log(None, "FC TCP client already running for %s:%s; skip duplicate" % target)
        return
    stop_fc_tcp_client()
    _fc_tcp_target = target
    _fc_tcp_running = True
    _fc_tcp_gen += 1
    my_gen = _fc_tcp_gen

    def loop():
        """TCP client 背景執行緒：連線飛控、讀取 MAVLink、送出要求封包並自動重連。"""
        server = _get_server()
        if server is None:
            log(None, "FC TCP client aborted: MAVLink server not started")
            return
        controller = server.controller
        ctx = server.context
        while _fc_tcp_running and my_gen == _fc_tcp_gen:
            sock = None
            parser = StreamMavlinkParser(
                controller,
                "tcp:%s:%s" % (host, port),
                sink=server.sink,
                status_provider=server.status_text,
                logger=lambda msg, _ctx=ctx: log(_ctx, msg),
            )
            try:
                sock = socket.create_connection((str(host), int(port)), timeout=5.0)
                sock.settimeout(0.2)
                log(ctx, "FC TCP client connected %s:%s" % (host, port))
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
                log(ctx, "FC TCP client exception: %s" % e)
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
    server = _get_server()
    if server is None:
        return
    if _usb_parser is None or _usb_parser.controller is not server.controller:
        _usb_parser = StreamMavlinkParser(
            server.controller,
            "usb-serial",
            sink=server.sink,
            status_provider=server.status_text,
            logger=lambda msg, _ctx=server.context: log(_ctx, msg),
        )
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
