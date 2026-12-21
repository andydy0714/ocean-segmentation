package com.ocean.segmentation;

/** Python MAVLink / 飛控控制器回呼 Java 外殼的介面。 */
public interface MavlinkEvents {
    void onCaptureStart(String reason);
    void onCaptureStop(String reason);
}
