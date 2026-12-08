package com.weiguang.drcontroller.hardware.radar;

/**
 * 毫米波雷达的一组最新业务数据。
 *
 * 协议中的“有人/无人、距离、呼吸速率、心率”分别来自：
 * 0x0F09、0x0A16、0x0A14、0x0A15。
 */
public final class RadarReading {

    private final boolean connected;
    private final String deviceName;
    private final String targetStatus;
    private final String distance;
    private final String breathRate;
    private final String heartRate;
    private final float totalPhase;
    private final float breathPhase;
    private final float heartPhase;
    private final long dataTimeMillis;
    private final boolean phaseFrame;

    public RadarReading(
            boolean connected,
            String deviceName,
            String targetStatus,
            String distance,
            String breathRate,
            String heartRate,
            long dataTimeMillis
    ) {
        this(connected, deviceName, targetStatus, distance, breathRate, heartRate,
                Float.NaN, Float.NaN, Float.NaN, dataTimeMillis);
    }

    public RadarReading(
            boolean connected,
            String deviceName,
            String targetStatus,
            String distance,
            String breathRate,
            String heartRate,
            float totalPhase,
            float breathPhase,
            float heartPhase,
            long dataTimeMillis
    ) {
        this(connected, deviceName, targetStatus, distance, breathRate, heartRate,
                totalPhase, breathPhase, heartPhase, dataTimeMillis, false);
    }

    RadarReading(boolean connected, String deviceName, String targetStatus, String distance,
                 String breathRate, String heartRate, float totalPhase, float breathPhase,
                 float heartPhase, long dataTimeMillis, boolean phaseFrame) {
        this.connected = connected;
        this.deviceName = deviceName;
        this.targetStatus = targetStatus;
        this.distance = distance;
        this.breathRate = breathRate;
        this.heartRate = heartRate;
        this.totalPhase = totalPhase;
        this.breathPhase = breathPhase;
        this.heartPhase = heartPhase;
        this.dataTimeMillis = dataTimeMillis;
        this.phaseFrame = phaseFrame;
    }

    public boolean isPhaseFrame() { return phaseFrame; }

    public static RadarReading empty() {
        return new RadarReading(
                false,
                "毫米波雷达：--",
                "未检测到物体",
                "-- cm",
                "-- bpm",
                "-- bpm",
                0L
        );
    }

    public boolean isConnected() {
        return connected;
    }

    public String getDeviceName() {
        return deviceName;
    }

    public String getTargetStatus() {
        return targetStatus;
    }

    public String getDistance() {
        return distance;
    }

    public String getBreathRate() {
        return breathRate;
    }

    public String getHeartRate() {
        return heartRate;
    }

    public float getTotalPhase() { return totalPhase; }

    public float getBreathPhase() { return breathPhase; }

    public float getHeartPhase() { return heartPhase; }

    public boolean hasPhaseData() {
        return !Float.isNaN(totalPhase)
                || !Float.isNaN(breathPhase)
                || !Float.isNaN(heartPhase);
    }

    public long getDataTimeMillis() {
        return dataTimeMillis;
    }
}
