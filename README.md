# Battery Monitor

A starter Android app for viewing live battery information.

## Build
Push to `main` or run **Actions → Build Android APK → Run workflow**. The workflow builds a debug APK and uploads it as the `BatteryMonitor-debug` artifact.

## Current scope
- Battery percentage and charging state
- Battery temperature, voltage, current and estimated instantaneous power
- Battery health status
- Light dashboard UI

## Important limitations
Historical chart logging is not implemented yet, so the history panels intentionally show an empty state rather than fabricated readings. Current and power readings depend on what the Android device exposes; some devices return unavailable or zero values.

The app does not request network, location, accessibility, or device-admin permissions and does not transmit battery data.


Latest build includes scroll-collapsing page headings, app usage details, and screen-state tracking.
