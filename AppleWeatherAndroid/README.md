# Weather Android

Standalone native Android weather app with an original immersive interface inspired by modern mobile weather apps. It does not use Apple's code, trademarks, or proprietary assets.

## Implemented in this branch
- Live current conditions, 24-hour temperature / precipitation chance / wind views, and a 10-day forecast from Open-Meteo.
- Location permission flow, last-known location lookup, one-shot location refresh, reverse-geocoded city label, and Homs fallback coordinates.
- Animated gradient weather scene, hourly chart, selectable daily details, feels-like, humidity, wind direction/speed/gusts, UV, visibility estimate, pressure, sunrise and sunset.
- Full-screen OpenStreetMap view with RainViewer precipitation radar and local temperature/wind readout.
- GitHub Actions debug APK workflow.

## Important limitations
- The map's Rain layer is a live precipitation radar. Temperature and Wind selections currently show the current-location reading; they are not global gridded map overlays yet.
- Weather alerts, background push notifications, air-quality measurements, and a real-device QA pass are not implemented yet.
- The app is not complete until the GitHub Actions build succeeds and the APK is installed and tested on an Android phone.

Build output: app/build/outputs/apk/debug/app-debug.apk.
