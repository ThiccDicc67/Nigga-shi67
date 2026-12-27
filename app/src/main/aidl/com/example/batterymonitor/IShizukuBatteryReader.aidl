package com.example.batterymonitor;

interface IShizukuBatteryReader {
    String readBatteryAttributes();
    void destroy() = 16777114;
}
