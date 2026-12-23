package com.ocean.segmentation;

/**
 * USB serial 位元組傳輸介面：由 MavlinkGateway 實作，讓 UsbSerialBridge 不直接依賴 PyBridge。
 */
public interface UsbSerialTransport {

    // 把 USB serial 讀到的 hex 位元組送入 Python MAVLink parser。
    void feedHex(String hex);

    // 取出 Python 準備經 USB serial 送出的 hex 封包。
    String takeTxHex();
}
