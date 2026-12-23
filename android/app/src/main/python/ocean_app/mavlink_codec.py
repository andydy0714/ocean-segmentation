"""MAVLink v1/v2 最小子集：常數、CRC、打包與封包框架解析。"""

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


def crc_accum_byte(b, crc):
    """計算 MAVLink X.25 CRC 的單一位元組累加。"""
    tmp = (b ^ (crc & 0xFF)) & 0xFF
    tmp ^= (tmp << 4) & 0xFF
    crc = ((crc >> 8) ^ (tmp << 8) ^ (tmp << 3) ^ (tmp >> 4)) & 0xFFFF
    return crc


def crc_extra(msgid):
    """查詢各 MAVLink 訊息 ID 對應的 CRC_EXTRA 值。"""
    return {MSG_HEARTBEAT: 50, MSG_REQUEST_DATA_STREAM: 148,
            MSG_COMMAND_LONG: 152, MSG_COMMAND_ACK: 143,
            MSG_STATUSTEXT: 83}.get(msgid, 0)


def pack_v1(seq, msgid, payload, sysid=SYSID, compid=COMPID):
    """打包 MAVLink v1 封包（標頭、payload、CRC）並可指定 sysid/compid。"""
    body = (bytes([len(payload), seq & 0xFF, sysid & 0xFF, compid & 0xFF,
                   msgid & 0xFF]) + bytes(payload))
    crc = 0xFFFF
    for b in body:
        crc = crc_accum_byte(b, crc)
    crc = crc_accum_byte(crc_extra(msgid), crc)
    return b"\xfe" + body + bytes([crc & 0xFF, (crc >> 8) & 0xFF])


def parse_frame(buf, pos):
    """解析緩衝區中從 pos 開始的 MAVLink v1/v2 封包框架。

    回傳 `(frame_len, msgid, payload_offset)`；資料不足時回傳 None。
    呼叫端需先確認 buf[pos] 是 0xFE 或 0xFD。
    """
    magic = buf[pos]
    if magic == 0xFE:
        if len(buf) - pos < 2:
            return None
        plen = buf[pos + 1]
        frame_len = 8 + plen
        if len(buf) - pos < frame_len:
            return None
        msgid = buf[pos + 5]
        return frame_len, msgid, pos + 6
    if magic == 0xFD:
        if len(buf) - pos < 10:
            return None
        plen = buf[pos + 1]
        incompat = buf[pos + 2]
        sig_len = 13 if (incompat & 0x01) else 0
        frame_len = 12 + plen + sig_len
        if len(buf) - pos < frame_len:
            return None
        msgid = (buf[pos + 7] | (buf[pos + 8] << 8)
                 | (buf[pos + 9] << 16))
        return frame_len, msgid, pos + 10
    return None


def magic_valid(value):
    """判斷位元組是否為支援的 MAVLink magic byte。"""
    return value == 0xFE or value == 0xFD
