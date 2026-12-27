package com.example.batterymonitor;

interface IShizukuBatteryReader {
    String readBatteryAttributes() = 1;
    void destroy() = 16777114;
}
