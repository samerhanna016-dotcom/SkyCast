# Weather Android

A standalone native Android weather application with an original, immersive weather-first interface. It is independent of the legacy SkyCast UI and does not use Apple's code, trademarks, or proprietary assets.

## Implemented features
- Live current weather, local day/night state, condition-specific animated sky effects, and GPS/network location lookup, persisted last-selected coordinates and resolved village/locality name across app restarts, with a Homs fallback only before a location is available.
- 24-hour hourly forecast with Conditions / Precipitation / Wind modes and chart.
- 10-day forecast; selecting a day reveals that day's hourly temperature curve and hourly precipitation probabilities.
- Feels-like temperature, humidity, wind direction/speed/gusts, UV index, visibility, pressure, sunrise/sunset path, and air quality (European AQI, PM2.5, PM10, ozone).
- Full-screen, worldwide Leaflet/OpenStreetMap map:
  - RainViewer precipitation radar with automatic frame animation.
  - Temperature and wind overlays populated from live Open-Meteo grid points as the map is panned/zoomed.
- Syrian official weather alerts from ClimWeb: only active weather-related warning categories are included; non-weather items such as road closures and unexploded-ordnance notices are excluded.
- Local model-based warnings for forecast thunderstorms, strong wind gusts, and high precipitation probability.
- An ongoing current-weather notification showing saved locality, current condition, and temperature; WorkManager refreshes it every 15 minutes while the app is closed (subject to Android battery/network scheduling and notification permission).
- App display name and adaptive weather-themed launcher icon: Samer Weather.
- GitHub Actions debug APK workflow.

## Operational notes and limits
- Background alert delivery is on-device periodic monitoring, not Firebase Cloud Messaging. Android may defer periodic work under battery optimization; it is not an exact-time emergency alert channel.
- Temperature and wind map layers are live sampled grid markers/arrows, not a high-resolution interpolated satellite-style raster.
- Weather effects are animated Compose scenes/particles, not photographic 3D video backgrounds.
- A successful CI build is required before sharing an APK. A real-device installation and sensor/location/notification QA pass can only be completed on a physical Android phone.

## Build output
`app/build/outputs/apk/debug/app-debug.apk`
