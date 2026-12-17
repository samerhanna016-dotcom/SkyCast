import type { CapacitorConfig } from '@capacitor/cli'
const config: CapacitorConfig = {
  appId: 'com.skycast.weather',
  appName: 'SkyCast Weather',
  webDir: 'dist',
  bundledWebRuntime: false,
  plugins: {
    Geolocation: { permissions: { location: 'يحتاج التطبيق إلى موقعك لعرض الطقس المحلي.' } }
  }
}
export default config