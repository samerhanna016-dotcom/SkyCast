import { useEffect, useMemo, useRef, useState } from 'react'
import { Geolocation } from '@capacitor/geolocation'
import { LocalNotifications } from '@capacitor/local-notifications'
import { PushNotifications } from '@capacitor/push-notifications'
import { MapContainer, TileLayer, Marker, Popup, CircleMarker, Tooltip, useMap } from 'react-leaflet'
import L from 'leaflet'
import { MapPin, LocateFixed, Wind, Droplets, Sun, Gauge, Leaf, Thermometer, Sunrise, Sunset, CloudRain, RefreshCw, Maximize2, Minimize2, Layers, Search, X, Bell, AlertTriangle } from 'lucide-react'

type Weather = {
  latitude:number; longitude:number; timezone:string; current:{temperature_2m:number; apparent_temperature:number; relative_humidity_2m:number; precipitation:number; weather_code:number; wind_speed_10m:number; wind_gusts_10m:number; wind_direction_10m:number; pressure_msl:number; is_day:number};
  hourly:{time:string[];temperature_2m:number[];precipitation_probability:number[];weather_code:number[];wind_speed_10m:number[];wind_direction_10m:number[];relative_humidity_2m:number[];uv_index:number[]};
  daily:{time:string[];weather_code:number[];temperature_2m_max:number[];temperature_2m_min:number[];sunrise:string[];sunset:string[];uv_index_max:number[]}
}
type Air = {current?:{european_aqi:number;pm2_5:number;pm10:number;nitrogen_dioxide:number;ozone:number}}
type MapWeatherPoint = {lat:number;lon:number;temperature:number;rain:number;wind:number;direction:number}
type MapLayer = 'rain'|'temperature'|'wind'|'radar'|'both'
type RadarFrame = {time:number;path:string}

type CapAlert = {id:string;title:string;event:string;severity:string;severityLabel:string;areas:string[];polygons:number[][][];circles:{lat:number;lon:number;radiusKm:number}[];sent:string;effective:string;expires:string;description:string;instruction:string;link:string}
const CAP_FEED='https://climweb.med.gov.sy/api/cap/rss.xml'
const capText=(node:Element|null,names:string[])=>{if(!node)return '';for(const n of names){const e=node.getElementsByTagNameNS('*',n)[0]??node.getElementsByTagName(n)[0];if(e?.textContent?.trim())return e.textContent.trim()}return ''}
function parseCapFeed(xml:string):CapAlert[]{
 const doc=new DOMParser().parseFromString(xml,'text/xml');if(doc.querySelector('parsererror'))throw new Error('Invalid CAP RSS')
 return Array.from(doc.querySelectorAll('item')).map((item,i)=>{
  const raw=capText(item,['encoded','description']);let cap:Document|null=null
  if(raw.includes('<alert')||raw.includes('&lt;alert')){try{cap=new DOMParser().parseFromString(raw.replace(/&lt;/g,'<').replace(/&gt;/g,'>').replace(/&quot;/g,'"').replace(/&amp;/g,'&'),'text/xml')}catch{}}
  const root=cap?.documentElement??null,info=root?.getElementsByTagNameNS('*','info')[0]??null
  const severity=info?capText(info,['severity']):''
  const areaNodes=info?Array.from(info.getElementsByTagNameNS('*','area')):[]
  const areas=areaNodes.map(a=>capText(a,['areaDesc'])).filter(Boolean)
  const polygons=areaNodes.flatMap(area=>Array.from(area.getElementsByTagNameNS('*','polygon')).map(node=>node.textContent?.trim()||'').map(rawPolygon=>rawPolygon.split(/\s+/).map(pair=>pair.split(',').map(Number)).filter(pair=>pair.length===2&&pair.every(Number.isFinite))).filter(points=>points.length>=3))
  const circles=areaNodes.flatMap(area=>Array.from(area.getElementsByTagNameNS('*','circle')).map(node=>node.textContent?.trim()||'').map(rawCircle=>{const values=rawCircle.split(/\s+/).map(Number);return {lat:values[0],lon:values[1],radiusKm:values[2]}}).filter(circle=>Number.isFinite(circle.lat)&&Number.isFinite(circle.lon)&&Number.isFinite(circle.radiusKm)&&circle.radiusKm>0))
  const title=(info?capText(info,['headline'])||capText(info,['event']):'')||capText(item,['title'])||'تحذير جوي رسمي'
  return {id:(root&&capText(root,['identifier']))||capText(item,['link'])||title+i,title,event:info?capText(info,['event']):title,severity,severityLabel:severity==='Extreme'?'شديد جداً':severity==='Severe'?'شديد':severity==='Moderate'?'متوسط':severity==='Minor'?'محدود':severity||'غير محدد',areas,polygons,circles,sent:root?capText(root,['sent']):capText(item,['pubDate']),effective:info?capText(info,['effective']):'',expires:info?capText(info,['expires']):'',description:info?capText(info,['description']):raw.replace(/<[^>]*>/g,' ').trim(),instruction:info?capText(info,['instruction']):'',link:capText(item,['link'])}
 }).filter(a=>a.title).slice(0,20)
}

function pointInPolygon(lat:number,lon:number,polygon:number[][]){
 let inside=false
 for(let i=0,j=polygon.length-1;i<polygon.length;j=i++){
  const [yi,xi]=polygon[i],[yj,xj]=polygon[j]
  const crosses=((yi>lat)!==(yj>lat))&&(lon<(xj-xi)*(lat-yi)/(yj-yi||1e-12)+xi)
  if(crosses)inside=!inside
 }
 return inside
}
function distanceKm(lat1:number,lon1:number,lat2:number,lon2:number){
 const rad=(v:number)=>v*Math.PI/180, dLat=rad(lat2-lat1),dLon=rad(lon2-lon1)
 const a=Math.sin(dLat/2)**2+Math.cos(rad(lat1))*Math.cos(rad(lat2))*Math.sin(dLon/2)**2
 return 6371*2*Math.atan2(Math.sqrt(a),Math.sqrt(1-a))
}
function isWeatherAlert(alert:CapAlert){
 const text=[alert.title,alert.event,alert.description,alert.instruction].join(' ').toLowerCase()
 return /(weather|meteorolog|thunder|storm|rain|flood|wind|snow|ice|frost|cold|heat|heatwave|dust|sandstorm|fog|hail|lightning|precipitation|عاصف|رعد|برق|مطر|أمطار|هطول|سيول|فيض|رياح|عاصفة|ثلج|جليد|صقيع|برد|حرارة|حر|غبار|أتربة|ضباب|بَرَد)/i.test(text)
}
function alertCoversPoint(alert:CapAlert,lat:number,lon:number){
 if(!alert.polygons.length&&!alert.circles.length)return true
 return alert.polygons.some(polygon=>pointInPolygon(lat,lon,polygon))||alert.circles.some(circle=>distanceKm(lat,lon,circle.lat,circle.lon)<=circle.radiusKm)
}

const weatherUrl = (lat:number, lon:number) => `https://api.open-meteo.com/v1/forecast?latitude=${lat}&longitude=${lon}&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,weather_code,wind_speed_10m,wind_gusts_10m,wind_direction_10m,pressure_msl,is_day&hourly=temperature_2m,precipitation_probability,weather_code,wind_speed_10m,wind_direction_10m,relative_humidity_2m,uv_index&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,uv_index_max&forecast_days=5&timezone=auto`
const airUrl = (lat:number, lon:number) => `https://air-quality-api.open-meteo.com/v1/air-quality?latitude=${lat}&longitude=${lon}&current=european_aqi,pm2_5,pm10,nitrogen_dioxide,ozone&timezone=auto`
const weatherLabel = (code:number) => code===0?'سماء صافية':code<=3?'غائم جزئياً':code<=48?'ضباب':code<=57?'رذاذ':code<=67?'مطر':code<=77?'ثلوج':code<=82?'زخات مطر':code<=86?'زخات ثلج':'عواصف رعدية'
const iconFor = (code:number) => code===0?'☀️':code<=3?'⛅':code<=48?'🌫️':code<=67?'🌧️':code<=77?'❄️':code<=82?'🌦️':'⛈️'
const dateLabel = (s:string) => new Date(s+'T12:00:00').toLocaleDateString('ar',{weekday:'long',day:'numeric',month:'short'})
const hourLabel = (s:string) => new Date(s).toLocaleTimeString('ar',{hour:'numeric'})
const compass = (deg:number) => ['شمال','شمال شرق','شرق','جنوب شرق','جنوب','جنوب غرب','غرب','شمال غرب'][Math.round(deg/45)%8]
const icon = new L.Icon({iconUrl:'https://unpkg.com/leaflet@1.9.4/dist/images/marker-icon.png',iconRetinaUrl:'https://unpkg.com/leaflet@1.9.4/dist/images/marker-icon-2x.png',shadowUrl:'https://unpkg.com/leaflet@1.9.4/dist/images/marker-shadow.png',iconSize:[25,41],iconAnchor:[12,41]})

function MapRecenter({center}:{center:[number,number]}) { const map=useMap(); useEffect(()=>{map.setView(center,map.getZoom())},[center,map]); return null }
function MapResize({expanded}:{expanded:boolean}) { const map=useMap(); useEffect(()=>{const frame=requestAnimationFrame(()=>map.invalidateSize());return()=>cancelAnimationFrame(frame)},[expanded,map]); return null }


async function scheduleWeatherAlerts(weather: Weather, placeName: string) {
  const isNative = (window as any).Capacitor?.isNativePlatform?.()
  if (!isNative) return 'تنبيهات الخلفية متاحة في نسخة Android فقط.'
  try {
    let permission = await LocalNotifications.checkPermissions()
    if (permission.display !== 'granted') permission = await LocalNotifications.requestPermissions()
    if (permission.display !== 'granted') return 'لم يتم منح إذن الإشعارات.'
    await LocalNotifications.createChannel({
      id: 'skycast-weather-alerts',
      name: 'تنبيهات الطقس',
      description: 'تحذيرات الرياح والعواصف والأمطار الشديدة',
      importance: 5,
      vibration: true
    })
    const now = Date.now()
    const alerts: {id:number; title:string; body:string; at:Date}[] = []
    const h = weather.hourly
    for (let i = 0; i < h.time.length; i++) {
      const at = new Date(h.time[i])
      if (at.getTime() <= now || at.getTime() > now + 24*60*60*1000) continue
      const wind = h.wind_speed_10m[i] ?? 0
      const code = h.weather_code[i] ?? 0
      const rain = h.precipitation_probability[i] ?? 0
      let title = ''
      let body = ''
      if (code >= 95) {
        title = 'SkyCast · تحذير عواصف رعدية'
        body = `متوقع نشاط رعدي في ${placeName} حوالي ${hourLabel(h.time[i])}. تابع التحديثات واتخذ الاحتياطات.`
      } else if (wind >= 50) {
        title = 'SkyCast · تحذير رياح قوية'
        body = `متوقع رياح بسرعة ${Math.round(wind)} كم/س في ${placeName} حوالي ${hourLabel(h.time[i])}.`
      } else if (rain >= 85 && code >= 51) {
        title = 'SkyCast · احتمال أمطار مرتفع'
        body = `احتمال الهطول ${Math.round(rain)}% في ${placeName} حوالي ${hourLabel(h.time[i])}.`
      }
      if (title) alerts.push({id: 41000 + i, title, body, at})
    }
    await LocalNotifications.cancel({ notifications: (await LocalNotifications.getPending()).notifications.filter(n => n.id >= 41000 && n.id < 42000) })
    if (alerts.length) {
      await LocalNotifications.schedule({ notifications: alerts.map(a => ({
        id: a.id, title: a.title, body: a.body, schedule: { at: a.at },
        channelId: 'skycast-weather-alerts', smallIcon: 'ic_stat_icon_config_sample'
      })) })
    }
    return alerts.length
      ? `تمت جدولة ${alerts.length} تنبيه خلال الـ24 ساعة القادمة. يلزم تحديث الطقس لإعادة جدولة أي تغيّر جديد.`
      : 'لا توجد حالياً تحذيرات تتجاوز حدود التنبيه خلال الـ24 ساعة القادمة.'
  } catch (e) {
    return 'تعذّر إعداد التنبيهات. تأكد من أذونات الإشعارات ثم أعد المحاولة.'
  }
}

export default function App(){
  const [place,setPlace]=useState('موقعي الحالي')
  const [query,setQuery]=useState('')
  const [coords,setCoords]=useState<[number,number]>([33.5138,36.2765])
  const [data,setData]=useState<Weather|null>(null)
  const [air,setAir]=useState<Air|null>(null)
  const [loading,setLoading]=useState(false)
  const [error,setError]=useState('')
  const [selectedDay,setSelectedDay]=useState(0)
  const [detail,setDetail]=useState<string|null>(null)
  const [selectedHour,setSelectedHour]=useState<number|null>(null)
  const [showSearch,setShowSearch]=useState(false)
  const [notice,setNotice]=useState('')
  const [pushStatus,setPushStatus]=useState('')
  const [selectedWeatherAlert,setSelectedWeatherAlert]=useState<CapAlert|null>(null)
  const pushListenersReady=useRef(false)
  const [chartExpanded,setChartExpanded]=useState(false)
  const [clockNow,setClockNow]=useState(Date.now())
  const [officialAlerts,setOfficialAlerts]=useState<CapAlert[]>([])
  const [capLoading,setCapLoading]=useState(false)
  const [capError,setCapError]=useState('')
  const [capUpdated,setCapUpdated]=useState('')
  const [showAlertHistory,setShowAlertHistory]=useState(false)
  const [mapLayer,setMapLayer]=useState<MapLayer>('rain')
  const [mapPoints,setMapPoints]=useState<MapWeatherPoint[]>([])
  const [mapLoading,setMapLoading]=useState(false)
  const [mapExpanded,setMapExpanded]=useState(false)
  const [mapRefresh,setMapRefresh]=useState(0)
  const [radarFrames,setRadarFrames]=useState<RadarFrame[]>([])
  const [radarHost,setRadarHost]=useState('https://tilecache.rainviewer.com')
  const [radarIndex,setRadarIndex]=useState(-1)
  const [radarPlaying,setRadarPlaying]=useState(false)
  const [radarGenerated,setRadarGenerated]=useState(0)
  const [radarError,setRadarError]=useState('')
  const [showRadarCoverage,setShowRadarCoverage]=useState(false)
  const [alertHistory,setAlertHistory]=useState<CapAlert[]>(()=>{
    try{return JSON.parse(localStorage.getItem('skycast-cap-history')||'[]') as CapAlert[]}catch{return []}
  })

  useEffect(()=>{const timer=window.setInterval(()=>setClockNow(Date.now()),30000);return()=>window.clearInterval(timer)},[])
  useEffect(()=>{try{localStorage.setItem('skycast-cap-history',JSON.stringify(alertHistory.slice(0,100)))}catch{}},[alertHistory])

  async function load(lat:number,lon:number,name?:string){
    setLoading(true);setError('')
    try{
      const [w,a]=await Promise.all([fetch(weatherUrl(lat,lon)).then(r=>{if(!r.ok)throw new Error('تعذر جلب بيانات الطقس');return r.json()}),fetch(airUrl(lat,lon)).then(r=>r.ok?r.json():null)])
      setData(w);setAir(a);setCoords([lat,lon]);if(name)setPlace(name)
    }catch(e){setError('ما قدرنا نجيب البيانات حالياً. تأكد من اتصال الإنترنت وحاول مرة ثانية.')}
    finally{setLoading(false)}
  }
  useEffect(()=>{locate();loadOfficialAlerts()},[])
  useEffect(()=>{
    let active=true
    const controller=new AbortController()
    const loadRadar=async()=>{
      try{
        const response=await fetch('https://api.rainviewer.com/public/weather-maps.json',{signal:controller.signal,cache:'no-store'})
        if(!response.ok)throw new Error('Radar feed unavailable')
        const payload=await response.json()
        const frames=(payload.radar?.past??[]).filter((frame:RadarFrame)=>Number.isFinite(frame.time)&&typeof frame.path==='string').sort((a:RadarFrame,b:RadarFrame)=>a.time-b.time)
        if(!frames.length||!payload.host)throw new Error('No radar frames available')
        if(active){setRadarHost(payload.host);setRadarFrames(frames);setRadarIndex(frames.length-1);setRadarGenerated(Number(payload.generated)||0);setRadarError('')}
      }catch(error){
        if(active&&!controller.signal.aborted)setRadarError('تعذّر جلب صور الرادار حالياً. تحقق من الاتصال وحاول التحديث.')
      }
    }
    loadRadar()
    const refresh=window.setInterval(loadRadar,5*60*1000)
    return()=>{active=false;controller.abort();window.clearInterval(refresh)}
  },[mapRefresh])
  useEffect(()=>{
    if(!radarPlaying||radarFrames.length<2)return
    const timer=window.setInterval(()=>setRadarIndex(index=>index>=radarFrames.length-1?0:index+1),750)
    return()=>window.clearInterval(timer)
  },[radarPlaying,radarFrames.length])
  useEffect(()=>{
    const offsets:[number,number][]=[[-0.35,-0.35],[-0.35,0],[-0.35,0.35],[0,-0.35],[0,0],[0,0.35],[0.35,-0.35],[0.35,0],[0.35,0.35]]
    const locations=offsets.map(([lat,lon])=>[coords[0]+lat,coords[1]+lon] as [number,number])
    const controller=new AbortController()
    setMapLoading(true)
    const url='https://api.open-meteo.com/v1/forecast?latitude='+locations.map(p=>p[0]).join(',')+'&longitude='+locations.map(p=>p[1]).join(',')+'&hourly=temperature_2m,precipitation_probability,wind_speed_10m,wind_direction_10m&forecast_days=1&timezone=UTC'
    fetch(url,{signal:controller.signal}).then(response=>{if(!response.ok)throw new Error('Map weather unavailable');return response.json()}).then(payload=>{
      if(controller.signal.aborted)return
      const rows=Array.isArray(payload)?payload:[payload]
      if(rows.length!==locations.length||rows.some((row:any)=>!row.hourly?.time?.length))throw new Error('Incomplete map forecast')
      const points=rows.map((row:any,index:number)=>{
        const times:string[]=row.hourly?.time??[]
        let nearest=0,best=Number.POSITIVE_INFINITY
        times.forEach((time:string,i:number)=>{const delta=Math.abs(Date.parse(time+'Z')-Date.now());if(delta<best){best=delta;nearest=i}})
        return {lat:locations[index][0],lon:locations[index][1],temperature:Number(row.hourly?.temperature_2m?.[nearest]??0),rain:Number(row.hourly?.precipitation_probability?.[nearest]??0),wind:Number(row.hourly?.wind_speed_10m?.[nearest]??0),direction:Number(row.hourly?.wind_direction_10m?.[nearest]??0)}
      }).filter((point:MapWeatherPoint)=>Number.isFinite(point.temperature)&&Number.isFinite(point.rain)&&Number.isFinite(point.wind))
      setMapPoints(points)
    }).catch(()=>{if(!controller.signal.aborted)setMapPoints([])}).finally(()=>{if(!controller.signal.aborted)setMapLoading(false)})
    return()=>controller.abort()
  },[coords[0],coords[1],mapRefresh])
  async function loadOfficialAlerts(){
    setCapLoading(true);setCapError('')
    try{
      const response=await fetch(CAP_FEED,{cache:'no-store',headers:{Accept:'application/rss+xml, application/xml, text/xml'}})
      if(!response.ok)throw new Error('HTTP '+response.status)
      const alerts=parseCapFeed(await response.text())
      setOfficialAlerts(alerts)
      setAlertHistory(previous=>{
        const byId=new Map<string,CapAlert>()
        for(const item of alerts)byId.set(item.id,item)
        for(const item of previous)if(!byId.has(item.id))byId.set(item.id,item)
        return Array.from(byId.values()).slice(0,100)
      })
      setCapUpdated(new Date().toLocaleString('ar'))
    }catch{
      setCapError('تعذّر جلب التحذيرات الرسمية حالياً. قد يمنع اتصال المصدر أو إعدادات الوصول قراءة الموجز؛ لا تعتبر ذلك دليلاً على عدم وجود خطر.')
    }finally{setCapLoading(false)}
  }
  async function locate(){
    try{
      let p
      if((window as any).Capacitor?.isNativePlatform?.()){
        let permission=await Geolocation.checkPermissions()
        if(permission.location!=='granted'&&permission.coarseLocation!=='granted'){
          permission=await Geolocation.requestPermissions()
        }
        if(permission.location!=='granted'&&permission.coarseLocation!=='granted') throw new Error('LOCATION_PERMISSION_DENIED')
        p=await Geolocation.getCurrentPosition({enableHighAccuracy:false,timeout:25000,maximumAge:60000})
      }else{
        const pos=await new Promise<GeolocationPosition>((resolve,reject)=>navigator.geolocation.getCurrentPosition(resolve,reject,{enableHighAccuracy:false,timeout:25000,maximumAge:60000}))
        p={coords:pos.coords}
      }
      await load(p.coords.latitude,p.coords.longitude,'موقعي الحالي')
    }catch(e){
      await load(33.5138,36.2765,'دمشق')
      const reason=e instanceof Error?e.message:String(e)
      if(reason==='LOCATION_PERMISSION_DENIED'||reason.toLowerCase().includes('denied')){
        setError('إذن الموقع غير مفعّل لـ SkyCast. افتح إعدادات الهاتف ← التطبيقات ← SkyCast ← الأذونات ← الموقع، واسمح أثناء استخدام التطبيق.')
      }else if(reason.toLowerCase().includes('unavailable')||reason.toLowerCase().includes('location services')){
        setError('خدمة تحديد الموقع متوقفة أو غير متاحة. فعّل موقع الجهاز ثم اضغط زر تحديد الموقع مجدداً.')
      }else{
        setError('تعذّر تحديد موقعك حالياً. تأكد من تشغيل موقع الجهاز ومنح SkyCast إذن الموقع، ثم اضغط زر تحديد الموقع مجدداً.')
      }
    }
  }
  async function searchCity(){
    if(!query.trim())return
    try{
      const r=await fetch(`https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(query)}&count=1&language=ar&format=json`)
      const j=await r.json();if(!j.results?.length){setError('ما لقينا هالمدينة. جرّب اسم تاني.');return}
      const c=j.results[0];await load(c.latitude,c.longitude,[c.name,c.country].filter(Boolean).join('، '));setShowSearch(false);setQuery('')
    }catch{setError('تعذر البحث عن المدينة حالياً.')}
  }
  const current=data?.current
  const hourly=data?.hourly
  const daily=data?.daily
  const visibleOfficialAlerts=officialAlerts.filter(alert=>(!alert.expires||!Number.isFinite(Date.parse(alert.expires))||Date.parse(alert.expires)>clockNow)&&alertCoversPoint(alert,coords[0],coords[1])&&isWeatherAlert(alert))
  const dayHours=useMemo(()=>{
    if(!hourly||!daily)return []
    const date=daily.time[selectedDay]
    return hourly.time.map((t,i)=>({t,i})).filter(x=>x.t.slice(0,10)===date)
  },[hourly,daily,selectedDay])
  const chartMin=Math.min(...dayHours.map(x=>hourly?.temperature_2m[x.i]??0),0)-2
  const chartMax=Math.max(...dayHours.map(x=>hourly?.temperature_2m[x.i]??0),0)+2
  const chartPoints=dayHours.map((x)=>({x:30+Number(x.t.slice(11,13))*48,y:190-((hourly?.temperature_2m[x.i]??0)-chartMin)/(chartMax-chartMin||1)*135,temp:Math.round(hourly?.temperature_2m[x.i]??0),rain:Math.round(hourly?.precipitation_probability[x.i]??0)}))
  const chartLine=chartPoints.map((p,i)=>`${i?'L':'M'} ${p.x} ${p.y}`).join(' ')
  const tiles=[
    {key:'air',title:'جودة الهواء',value:air?.current?.european_aqi!=null?`AQI ${Math.round(air.current.european_aqi)}`:'—',sub:'مؤشر جودة الهواء',icon:Leaf,desc:`الجسيمات الدقيقة PM2.5: ${air?.current?.pm2_5?.toFixed(1)??'—'} µg/m³ · PM10: ${air?.current?.pm10?.toFixed(1)??'—'} µg/m³`},
    {key:'wind',title:'سرعة الرياح',value:`${Math.round(current?.wind_speed_10m??0)} كم/س`,sub:compass(current?.wind_direction_10m??0),icon:Wind,desc:`اتجاه الرياح ${compass(current?.wind_direction_10m??0)}، بسرعة ${Math.round(current?.wind_speed_10m??0)} كم/س.`},
    {key:'humidity',title:'الرطوبة',value:`${Math.round(current?.relative_humidity_2m??0)}%`,sub:'الرطوبة النسبية',icon:Droplets,desc:`نسبة الرطوبة الحالية ${Math.round(current?.relative_humidity_2m??0)} بالمئة.`},
    {key:'feels',title:'المحسوسة',value:`${Math.round(current?.apparent_temperature??0)}°`,sub:'درجة الحرارة المحسوسة',icon:Thermometer,desc:`درجة الحرارة التي يشعر بها الجسم ${Math.round(current?.apparent_temperature??0)} درجة.`},
    {key:'uv',title:'الأشعة فوق البنفسجية',value:`${(daily?.uv_index_max?.[0]??0).toFixed(1)}`,sub:'مؤشر UV اليوم',icon:Sun,desc:`أعلى مؤشر UV متوقع اليوم ${(daily?.uv_index_max?.[0]??0).toFixed(1)}.`},
    {key:'pressure',title:'الضغط الجوي',value:`${Math.round(current?.pressure_msl??0)} hPa`,sub:'ضغط سطح البحر',icon:Gauge,desc:`الضغط الجوي الحالي ${Math.round(current?.pressure_msl??0)} هيكتوباسكال.`}
  ]
  const sunriseMs=daily?.sunrise?.[0]?new Date(daily.sunrise[0]).getTime():0
  const sunsetMs=daily?.sunset?.[0]?new Date(daily.sunset[0]).getTime():0
  const sunProgress=sunriseMs&&sunsetMs?Math.max(0,Math.min(1,(clockNow-sunriseMs)/(sunsetMs-sunriseMs))):0.5
  const sunX=18+304*sunProgress
  const sunY=126-98*4*sunProgress*(1-sunProgress)
  const severeHours=hourly?.time.map((t,i)=>({t,i})).filter(({i})=>(hourly!.wind_speed_10m[i]??0)>=50 || ((hourly!.weather_code[i]??0)>=95) || ((hourly!.precipitation_probability[i]??0)>=85 && (hourly!.weather_code[i]??0)>=51)) ?? []
  const severeMessage=severeHours.length?`تنبيه جوي: متوقع ${severeHours.some(({i})=>(hourly!.weather_code[i]??0)>=95)?'عواصف رعدية':severeHours.some(({i})=>(hourly!.wind_speed_10m[i]??0)>=50)?'رياح قوية':'هطول غزير'} خلال ${hourLabel(severeHours[0].t)}.`:''
  async function enableAlerts(){
    if(!data){setNotice('انتظر حتى تكتمل بيانات الطقس ثم جرّب مرة ثانية.');return}
    const result = await scheduleWeatherAlerts(data, place)
    setNotice(typeof result === 'number' ? `تمت جدولة ${result} تنبيه محلي خلال الـ24 ساعة القادمة.` : result)
  }
  async function enablePush(){
    if(!(window as any).Capacitor?.isNativePlatform?.()){
      setPushStatus('تسجيل Push يحتاج نسخة Android مثبتة مع إعداد Firebase.')
      return
    }
    try{
      let permission=await PushNotifications.checkPermissions()
      if(permission.receive!=='granted')permission=await PushNotifications.requestPermissions()
      if(permission.receive!=='granted'){
        setPushStatus('لم يتم منح إذن الإشعارات. فعّله من إعدادات Android.')
        return
      }
      if(!pushListenersReady.current){
        await PushNotifications.addListener('registration',token=>{
          setPushStatus('تم تسجيل جهازك لدى Firebase (…'+token.value.slice(-6)+'). بقي ربط رمز الجهاز بخادم إرسال التنبيهات.')
        })
        await PushNotifications.addListener('registrationError',error=>{
          setPushStatus('فشل تسجيل Firebase: '+(error.error||'خطأ غير معروف'))
        })
        await PushNotifications.addListener('pushNotificationReceived',notification=>{
          setPushStatus('وصل إشعار Push: '+(notification.title||'تنبيه جديد'))
        })
        await PushNotifications.addListener('pushNotificationActionPerformed',action=>{
          setPushStatus('تم فتح إشعار: '+(action.notification.title||'تنبيه SkyCast'))
        })
        pushListenersReady.current=true
      }
      setPushStatus('جارٍ تسجيل الجهاز لدى Firebase...')
      await PushNotifications.register()
    }catch{
      setPushStatus('تعذّر تسجيل Push. تأكد من إعداد Firebase وملف google-services.json.')
    }
  }
  async function enableNotifications(){
    try{
      await enableAlerts()
      setPushStatus('الإشعارات المحلية جُدولت حسب توقعات الطقس. إشعارات Push عند إغلاق التطبيق غير مفعّلة بعد، ولن نحاول تسجيل Firebase قبل اكتمال خدمة الإرسال الخلفية.')
    }catch{
      setNotice('تعذّر تفعيل الإشعارات. تحقق من أذونات الإشعارات في إعدادات الهاتف ثم حاول مجدداً.')
    }
  }
  const bg=current?.weather_code!=null?(current.weather_code===0?'sunny':current.weather_code<=3?'cloudy':current.weather_code<=67?'rainy':'stormy'):'cloudy'
  return <main className={`app ${bg}`}>
    <div className="ambient one"/><div className="ambient two"/>
    <header className="topbar"><div><div className="eyebrow">SKYCAST WEATHER</div><h1>{place}</h1><p className="muted">توقعات دقيقة حولك</p></div><div className="head-actions"><button className="round" onClick={()=>setShowSearch(true)} aria-label="بحث"><Search/></button><button className="round" onClick={locate} aria-label="تحديد موقعي"><LocateFixed/></button><button className="round" onClick={()=>load(coords[0],coords[1],place)} aria-label="تحديث"><RefreshCw/></button></div></header>
    {showSearch&&<div className="searchbar"><input value={query} onChange={e=>setQuery(e.target.value)} onKeyDown={e=>e.key==='Enter'&&searchCity()} placeholder="ابحث عن مدينة..."/><button onClick={searchCity}>بحث</button><button className="close" onClick={()=>setShowSearch(false)}><X/></button></div>}
    {error&&<div className="error">{error}</div>}
    <button className={`weather-alert-summary glass ${visibleOfficialAlerts.length?'has-alerts':''}`} onClick={()=>visibleOfficialAlerts[0]&&setSelectedWeatherAlert(visibleOfficialAlerts[0])} disabled={!visibleOfficialAlerts.length} aria-label="فتح التحذير الجوي">
      <span className="weather-alert-icon"><AlertTriangle size={27}/></span><span className="weather-alert-text"><b>{visibleOfficialAlerts.length} {visibleOfficialAlerts.length===1?'Alert Now':'Alerts Now'}</b><strong>{visibleOfficialAlerts.length?visibleOfficialAlerts[0].severityLabel:'لا توجد تحذيرات جوية'}</strong></span><span className="weather-alert-chevron">›</span>
    </button>
    <section className="hero glass">
      <div className="hero-top"><span className="pill"><MapPin size={14}/> {place}</span><span className="live-dot">مباشر</span></div>
      <div className="hero-main"><div><div className="temperature">{Math.round(current?.temperature_2m??0)}<sup>°</sup></div><div className="condition">{weatherLabel(current?.weather_code??2)}</div><div className="feels">المحسوسة {Math.round(current?.apparent_temperature??0)}°</div></div><div className="weather-art" aria-hidden="true">{iconFor(current?.weather_code??2)}</div></div>
      <div className="hero-bottom"><span>أعلى {Math.round(daily?.temperature_2m_max?.[0]??0)}°</span><span>أدنى {Math.round(daily?.temperature_2m_min?.[0]??0)}°</span><span>هطول {current?.precipitation??0} مم</span></div>
    </section>

    <section className="section official-alerts-section">
      <div className="section-title"><div><span className="eyebrow">المصدر الرسمي السوري</span><h2>تحذيرات الطوارئ · CAP</h2></div><button className="cap-refresh" onClick={loadOfficialAlerts} disabled={capLoading}><RefreshCw size={15} className={capLoading?'spin':''}/> تحديث</button></div>
      <div className="cap-source glass"><span>وزارة الطوارئ وإدارة الكوارث · ClimWeb</span><a href="https://climweb.med.gov.sy/api/cap/rss.xml" target="_blank" rel="noreferrer">فتح موجز التحذيرات الرسمي</a>{capUpdated&&<small>آخر تحديث: {capUpdated}</small>}</div>
      {capLoading&&!officialAlerts.length&&<div className="cap-empty glass">جارٍ جلب التحذيرات الرسمية...</div>}
      {capError&&<div className="cap-error glass"><AlertTriangle size={17}/><span>{capError}</span></div>}
      {!capLoading&&!capError&&!officialAlerts.length&&<div className="cap-empty glass">لا توجد تحذيرات منشورة في الموجز الرسمي حالياً.</div>}
      {visibleOfficialAlerts.map(alert=><article role="button" tabIndex={0} onClick={()=>setSelectedWeatherAlert(alert)} onKeyDown={e=>{if(e.key==='Enter'||e.key===' ')setSelectedWeatherAlert(alert)}} className={`cap-alert glass cap-${alert.severity.toLowerCase()}`} key={alert.id}><div className="cap-alert-head"><div><b>{alert.title}</b><small>{alert.event}</small></div><span className="cap-severity">{alert.severityLabel}</span></div>{alert.areas.length>0&&<p><b>المناطق المشمولة:</b> {alert.areas.join('، ')}</p>}{alert.description&&<p>{alert.description}</p>}{alert.instruction&&<p><b>إرشادات السلامة:</b> {alert.instruction}</p>}<div className="cap-times">{alert.sent&&<span>الإصدار: {alert.sent}</span>}{alert.effective&&<span>البدء: {alert.effective}</span>}{alert.expires&&<span>الانتهاء: {alert.expires}</span>}</div>{alert.link&&<a href={alert.link} target="_blank" rel="noreferrer">تفاصيل التحذير</a>}</article>)}
      {officialAlerts.length>0&&!visibleOfficialAlerts.length&&<div className="cap-empty glass">التحذيرات المنشورة حالياً لا تشمل الإحداثيات المحددة ضمن حدودها الجغرافية المسجلة في CAP.</div>}
      <div className="cap-history-tools"><button className="cap-history-toggle" onClick={()=>setShowAlertHistory(v=>!v)}>{showAlertHistory?'إخفاء سجل التحذيرات':'عرض سجل التحذيرات'} · {alertHistory.length}</button><span>يُحفظ محلياً على هذا الجهاز</span></div>
      {showAlertHistory&&<div className="cap-history-list">{alertHistory.length?alertHistory.map(alert=><article className="cap-history-item glass" key={alert.id}><b>{alert.title}</b><span>{alert.severityLabel} · {alert.areas.join('، ')||'النطاق غير محدد'}</span><small>{alert.sent||'وقت الإصدار غير متوفر'}</small></article>):<div className="cap-empty glass">لا يوجد سجل محفوظ بعد.</div>}</div>}
      <p className="map-note">هذه التحذيرات من موجز CAP الرسمي. إذا تعذّر الاتصال بالمصدر، راجع القنوات الرسمية ولا تعتمد على التطبيق وحده.</p>
    </section>
    <section className="section">
      <div className="section-title"><div><span className="eyebrow">التوقعات</span><h2>توقعات 5 أيام</h2></div><span className="muted small">اضغط على يوم للتفاصيل</span></div>
      <div className="forecast glass">{daily?.time.map((d,i)=><button key={d} className={`day ${selectedDay===i?'active':''}`} onClick={()=>setSelectedDay(i)}><span>{i===0?'اليوم':dateLabel(d)}</span><b>{iconFor(daily.weather_code[i])}</b><strong>{Math.round(daily.temperature_2m_max[i])}°</strong><span className="muted">{Math.round(daily.temperature_2m_min[i])}°</span></button>)}</div>
      <div className={`chart-card glass ${chartExpanded?'chart-expanded':''}`}><div className="section-title"><div><h3>{dateLabel(daily?.time[selectedDay]??new Date().toISOString().slice(0,10))}</h3><p className="muted small">تطور الحرارة واحتمال الهطول والرياح خلال اليوم</p></div><div className="chart-actions"><span className="chart-badge">24 ساعة</span><button className="chart-expand" onClick={()=>setChartExpanded(v=>!v)} aria-label={chartExpanded?'تصغير الرسم البياني':'تكبير الرسم البياني'}>{chartExpanded?<Minimize2 size={17}/>:<Maximize2 size={17}/>}</button></div></div>
        {dayHours.length>0?<><div className="chart-legend"><span><i className="legend-temp"/> الحرارة °C</span><span><i className="legend-rain"/> احتمال المطر %</span><span><Wind size={12}/> اتجاه الرياح</span></div><div className="weather-graph-scroll"><svg className="weather-graph" viewBox="0 0 1200 235" role="img" aria-label="منحنى الحرارة وأعمدة احتمال المطر لكل ساعة"><defs><linearGradient id="tempFill" x1="0" x2="0" y1="0" y2="1"><stop offset="0%" stopColor="#c7f477" stopOpacity=".32"/><stop offset="100%" stopColor="#c7f477" stopOpacity="0"/></linearGradient></defs>{[55,100,145,190].map(y=><line key={y} x1="0" x2="1200" y1={y} y2={y} stroke="#ffffff" strokeOpacity=".10" strokeDasharray="4 6"/>)}{chartPoints.map((p,i)=><g key={i}><rect x={p.x-9} y={190-p.rain*1.25} width="18" height={p.rain*1.25} rx="5" fill="#43c9ed" opacity=".72"/><text x={p.x} y={Math.max(42,184-p.rain*1.25)} textAnchor="middle" fontSize="10" fill="#a9eaff">{p.rain}%</text></g>)}{chartPoints.length>1&&<><path d={`${chartLine} L ${chartPoints[chartPoints.length-1].x} 200 L ${chartPoints[0].x} 200 Z`} fill="url(#tempFill)"/><path d={chartLine} fill="none" stroke="#c7f477" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round"/></>}{chartPoints.map((p,i)=><g key={`t${i}`}><circle cx={p.x} cy={p.y} r="3.5" fill="#e7ffad" stroke="#203b54" strokeWidth="2"/><text x={p.x} y={p.y-12} textAnchor="middle" fontSize="11" fill="#f5ffdf">{p.temp}°</text><path d="M -5 4 L 0 -5 L 5 4 M 0 -5 L 0 7" transform={`translate(${p.x},205) rotate(${hourly!.wind_direction_10m[dayHours[i].i]??0})`} fill="none" stroke="#9de8ff" strokeWidth="1.5" strokeLinecap="round"/><text x={p.x} y="228" textAnchor="middle" fontSize="10" fill="#c4d8eb">{hourLabel(dayHours[i].t)}</text></g>)}</svg></div>
        <div className="hourly-strip">{dayHours.map((x)=>{const rain=Math.round(hourly!.precipitation_probability[x.i]??0);return <button key={x.t} className={`hour-chip ${selectedHour===x.i?'chosen':''}`} onClick={()=>setSelectedHour(x.i)}><span>{hourLabel(x.t)}</span><b>{iconFor(hourly!.weather_code[x.i])}</b><strong>{Math.round(hourly!.temperature_2m[x.i])}°</strong><em><CloudRain size={12}/>{rain}%</em><small><Wind size={11}/> {Math.round(hourly!.wind_speed_10m[x.i])} كم/س</small></button>})}</div>
        {selectedHour!==null&&hourly&&<div className="hour-detail"><div><b>تفاصيل الساعة {hourLabel(hourly.time[selectedHour])}</b><span>{weatherLabel(hourly.weather_code[selectedHour])}</span></div><strong>{Math.round(hourly.temperature_2m[selectedHour])}°</strong><span className="rain-prob"><CloudRain size={14}/> احتمال المطر {Math.round(hourly.precipitation_probability[selectedHour]??0)}%</span><span><Wind size={14}/> {Math.round(hourly.wind_speed_10m[selectedHour])} كم/س · {compass(hourly.wind_direction_10m?.[selectedHour]??0)}</span></div>}</>:<p className="muted">يتم تحميل الرسم البياني...</p>}</div>
    </section>
    <section className="section">
      <div className="section-title"><div><span className="eyebrow">تفاصيل مباشرة</span><h2>تفاصيل الطقس</h2></div></div>
      <div className="metric-grid">{tiles.map(t=><button className="metric glass" key={t.key} onClick={()=>setDetail(t.key)}><div className="metric-head"><span>{t.title}</span><t.icon size={20}/></div><strong>{t.value}</strong><small>{t.sub}</small><div className="metric-arc"><span/></div></button>)}</div>
    </section>
    <section className="section">
      <div className="section-title"><div><span className="eyebrow">حركة الشمس</span><h2>الشروق والغروب</h2></div></div>
      <div className="sun-arc-card glass"><div className="sun-arc-head"><span><Sunrise size={16}/> {daily?.sunrise?.[0]?new Date(daily.sunrise[0]).toLocaleTimeString('ar',{hour:'2-digit',minute:'2-digit'}):'—'}</span><b>مسار الشمس اليوم</b><span>{daily?.sunset?.[0]?new Date(daily.sunset[0]).toLocaleTimeString('ar',{hour:'2-digit',minute:'2-digit'}):'—'} <Sunset size={16}/></span></div><svg viewBox="0 0 340 150" className="sun-arc" role="img" aria-label="قوس مسار الشمس بين الشروق والغروب"><path d="M 18 126 Q 170 -70 322 126" fill="none" stroke="#f6d48b" strokeWidth="2" strokeDasharray="5 5"/><path d="M 18 126 Q 170 -70 322 126 L 18 126" fill="url(#sunArea)" opacity=".15"/><defs><linearGradient id="sunArea" x1="0" y1="0" x2="0" y2="1"><stop stopColor="#ffd477"/><stop offset="1" stopColor="#ffd477" stopOpacity="0"/></linearGradient></defs><path d="M 18 126 H 322" stroke="#ffffff55"/><circle cx={sunX} cy={sunY} r="12" fill="#ffd477" stroke="#fff1bd" strokeWidth="3"/><g fill="#d5e4f2" fontSize="9"><text x="18" y="142">شروق</text><text x="322" y="142" textAnchor="end">غروب</text><text x="170" y="10" textAnchor="middle">الظهر</text></g></svg><p>مسار الشمس محسوب من وقت الشروق والغروب المحليين.</p></div>
      <div className="wind-card glass">
        <div className="wind-card-title"><div><span className="eyebrow">حركة الهواء</span><h3>تفاصيل الرياح</h3></div><Wind size={22}/></div>
        <div className="wind-card-body">
          <div className="wind-compass" style={{'--wind-angle':`${current?.wind_direction_10m??0}deg`} as React.CSSProperties}>
            <span className="compass-n">N</span><span className="compass-e">E</span><span className="compass-s">S</span><span className="compass-w">W</span>
            <div className="wind-needle"><Wind size={26}/></div>
          </div>
          <div className="wind-readings">
            <div><small>سرعة الرياح</small><strong>{Math.round(current?.wind_speed_10m??0)} <i>كم/س</i></strong></div>
            <div><small>الهبات القصوى</small><strong>{Math.round(current?.wind_gusts_10m??0)} <i>كم/س</i></strong></div>
            <div><small>الاتجاه</small><strong>{compass(current?.wind_direction_10m??0)}</strong></div>
          </div>
        </div>
        <p className="wind-footnote">قراءات الرياح الحالية من Open-Meteo.</p>
      </div>
    </section>
    <section className="section">
      <div className="section-title"><div><span className="eyebrow">استكشف الأجواء</span><h2>خريطة الطقس</h2></div><span className="muted small">بيانات توقعات حقيقية</span></div>
      <div className={"map-shell glass "+(mapExpanded?'map-expanded':'')}>
        <div className="map-toolbar">
          <div className="map-layer-switch" role="group" aria-label="طبقة الطقس">
            <button className={mapLayer==='rain'?'active':''} onClick={()=>setMapLayer('rain')}><CloudRain size={14}/> المطر</button>
            <button className={mapLayer==='temperature'?'active':''} onClick={()=>setMapLayer('temperature')}><Thermometer size={14}/> الحرارة</button>
            <button className={mapLayer==='wind'?'active':''} onClick={()=>setMapLayer('wind')}><Wind size={14}/> الرياح</button>
            <button className={mapLayer==='radar'?'active':''} onClick={()=>{setMapLayer('radar');setRadarPlaying(false)}}><CloudRain size={14}/> رادار مباشر</button>
            <button className={mapLayer==='both'?'active':''} onClick={()=>{setMapLayer('both');setRadarPlaying(false)}}><Layers size={14}/> الاثنين معاً</button>
          </div>
          <div className="map-actions">
            {(mapLayer==='radar'||mapLayer==='both')&&<button className={showRadarCoverage?'active':''} onClick={()=>setShowRadarCoverage(v=>!v)} aria-label="إظهار تغطية الرادار">تغطية</button>}
            <button onClick={()=>setMapRefresh(v=>v+1)} aria-label="تحديث طبقة الطقس" disabled={mapLoading}><RefreshCw size={15} className={mapLoading?'spin':''}/></button>
            <button onClick={()=>setMapExpanded(v=>!v)} aria-label={mapExpanded?'تصغير الخريطة':'تكبير الخريطة'}>{mapExpanded?<Minimize2 size={16}/>:<Maximize2 size={16}/>}</button>
          </div>
        </div>
        <div className="map-wrap">
          <MapContainer center={coords} zoom={6} scrollWheelZoom={true} style={{height:mapExpanded?'calc(100dvh - 112px)':'300px',width:'100%'}}>
            <TileLayer attribution='&copy; OpenStreetMap contributors' url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"/>
            {mapLayer!=='radar'&&mapPoints.map((point,index)=>{
              const value=mapLayer==='rain'||mapLayer==='both'?point.rain:mapLayer==='temperature'?point.temperature:point.wind
              const color=mapLayer==='rain'||mapLayer==='both'?(value>=70?'#278bff':value>=40?'#20c4d8':value>=15?'#8bd8a8':'#8294a8'):mapLayer==='temperature'?(value<=0?'#72d5ff':value<=10?'#5798ff':value<=20?'#62d79a':value<=30?'#ffd45f':'#ff7777'):(value>=50?'#ff7777':value>=30?'#ffad58':value>=15?'#ffd45f':'#7ed5a5')
              return <CircleMarker key={index} center={[point.lat,point.lon]} radius={mapLayer==='rain'||mapLayer==='both'?Math.max(13,point.rain*.28):24} pathOptions={{color,fillColor:color,fillOpacity:mapLayer==='rain'?Math.max(.18,point.rain/100*.72):.48,weight:1,className:'skycast-weather-point'}}>
                <Tooltip direction="top" opacity={.95}>{mapLayer==='rain'||mapLayer==='both'?'احتمال المطر المتوقع: '+Math.round(point.rain)+'%':mapLayer==='temperature'?'الحرارة: '+Math.round(point.temperature)+'°C':'سرعة الرياح: '+Math.round(point.wind)+' كم/س'}</Tooltip>
              </CircleMarker>
            })}
            {mapLayer==='wind'&&mapPoints.map((point,index)=><Marker key={'wind-'+index} position={[point.lat,point.lon]} icon={L.divIcon({className:'skycast-wind-arrow',html:'<span style="transform:rotate('+point.direction+'deg)">↑</span>',iconSize:[28,28],iconAnchor:[14,14]})}><Tooltip>{Math.round(point.wind)} كم/س · {compass(point.direction)}</Tooltip></Marker>)}
            {(mapLayer==='radar'||mapLayer==='both')&&radarFrames[radarIndex]&&<TileLayer key={radarFrames[radarIndex].path} url={radarHost+radarFrames[radarIndex].path+'/256/{z}/{x}/{y}/2/1_0.png'} opacity={.78} maxNativeZoom={7} maxZoom={19} zIndex={250}/>}
            {(mapLayer==='radar'||mapLayer==='both')&&showRadarCoverage&&<TileLayer key="radar-coverage" url={radarHost+'/v2/coverage/0/256/{z}/{x}/{y}/0/0_0.png'} opacity={.55} maxNativeZoom={7} maxZoom={19} zIndex={260}/>}
            <Marker position={coords} icon={icon}><Popup>{place}</Popup></Marker>
            <MapRecenter center={coords}/>
            <MapResize expanded={mapExpanded}/>
          </MapContainer>
        </div>
        {(mapLayer==='radar'||mapLayer==='both')&&<div className="radar-timeline">
          <div className="radar-timeline-head"><strong>حركة الهطول المرصود</strong><span>{radarFrames[radarIndex]?new Date(radarFrames[radarIndex].time*1000).toLocaleTimeString('ar',{hour:'2-digit',minute:'2-digit'}):'لا توجد صورة متاحة'}</span></div>
          <input aria-label="الوقت التاريخي للرادار" type="range" min="0" max={Math.max(0,radarFrames.length-1)} value={Math.max(0,radarIndex)} disabled={!radarFrames.length} onChange={event=>{setRadarPlaying(false);setRadarIndex(Number(event.target.value))}}/>
          <div className="radar-timeline-controls"><button onClick={()=>setRadarIndex(v=>Math.max(0,v-1))} disabled={!radarFrames.length||radarIndex<=0}>السابق</button><button onClick={()=>setRadarPlaying(v=>!v)} disabled={radarFrames.length<2}>{radarPlaying?'إيقاف الحركة':'تشغيل الحركة'}</button><button onClick={()=>{setRadarPlaying(false);setRadarIndex(Math.max(0,radarFrames.length-1))}} disabled={!radarFrames.length}>الأحدث</button><small>{radarFrames.length?radarFrames.length+' صورة · آخر ساعتين تقريباً':'بانتظار بيانات الرادار'}</small></div>
        </div>}
        <div className="map-legend"><span><i className={"legend-dot "+(mapLayer==='radar'||mapLayer==='both'?'rain':mapLayer)}/>{mapLayer==='both'?'الرادار المرصود + توقع المطر':mapLayer==='radar'?'رادار الهطول · RainViewer':mapLayer==='rain'?'احتمال المطر %':mapLayer==='temperature'?'درجة الحرارة °C':'سرعة الرياح كم/س'}</span><small>{(mapLayer==='radar'||mapLayer==='both')?(radarError|| (radarGenerated?'آخر تحديث للرادار: '+new Date(radarGenerated*1000).toLocaleTimeString('ar',{hour:'2-digit',minute:'2-digit'}):'جارٍ جلب صور الرادار...')):mapLoading?'جارٍ تحميل بيانات المنطقة...':mapPoints.length?'توقعات Open-Meteo · شبكة 3×3 حول موقعك':'تعذّر تحميل طبقة الطقس؛ جرّب التحديث.'}</small></div>
      </div>
      <p className="map-note">{mapLayer==='both'?'تظهر صور الرادار المرصودة فوق خريطة التوقعات، وتظهر النقاط احتمال المطر المتوقع لكل نقطة. الرادار يعرض صوراً سابقة بفواصل تقارب 10 دقائق؛ تغطية سوريا غير مضمونة ويمكن فحصها بزر «تغطية».':mapLayer==='radar'?'رادار RainViewer يعرض صور الهطول السابقة فقط بفواصل تقارب 10 دقائق، مع شريط حركة. تغطية الرادار داخل سوريا غير مضمونة؛ فعّل «تغطية» للتحقق من المناطق التي تتوفر فيها بيانات.':'طبقات المطر والحرارة والرياح محسوبة من توقعات Open-Meteo لتسع نقاط حول موقعك، وليست راداراً. اضغط على النقاط لعرض القيمة.'} يمكنك تكبير الخريطة وتحريكها.</p>
      <p className="map-note">تنبيه: الإشعارات المجدولة مبنية على آخر توقع تم تحميله. التنبيه الموثوق عند إغلاق التطبيق يحتاج خادماً وإشعارات Push موصولة بمصدر إنذارات رسمي؛ هذه الميزة ما زالت غير مفعّلة.</p>
    </section>
    <footer><div className="footer-mark">☼ SKYCAST</div><p>البيانات الجوية: Open-Meteo · الخرائط: OpenStreetMap</p><p>قد تختلف دقة التوقعات حسب الموقع وتوفر البيانات.</p></footer>
    {selectedWeatherAlert&&<div className="modal-backdrop" onClick={()=>setSelectedWeatherAlert(null)}><div className="detail-modal glass weather-alert-modal" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={()=>setSelectedWeatherAlert(null)}><X/></button><AlertTriangle size={30}/><h2>{selectedWeatherAlert.title}</h2><strong className="modal-value">{selectedWeatherAlert.severityLabel}</strong>{selectedWeatherAlert.areas.length>0&&<p><b>المناطق المشمولة:</b> {selectedWeatherAlert.areas.join('، ')}</p>}{selectedWeatherAlert.description&&<p>{selectedWeatherAlert.description}</p>}{selectedWeatherAlert.instruction&&<p><b>إرشادات السلامة:</b> {selectedWeatherAlert.instruction}</p>}<div className="cap-times">{selectedWeatherAlert.sent&&<span>الإصدار: {selectedWeatherAlert.sent}</span>}{selectedWeatherAlert.effective&&<span>البدء: {selectedWeatherAlert.effective}</span>}{selectedWeatherAlert.expires&&<span>الانتهاء: {selectedWeatherAlert.expires}</span>}</div>{selectedWeatherAlert.link&&<a href={selectedWeatherAlert.link} target="_blank" rel="noreferrer">المصدر الرسمي للتحذير</a>}</div></div>}
    {detail&&<div className="modal-backdrop" onClick={()=>setDetail(null)}><div className="detail-modal glass" onClick={e=>e.stopPropagation()}><button className="modal-close" onClick={()=>setDetail(null)}><X/></button>{tiles.filter(t=>t.key===detail).map(t=><div key={t.key}><t.icon size={30}/><h2>{t.title}</h2><strong className="modal-value">{t.value}</strong><p>{t.desc}</p>{detail==='air'&&<p>الملوثات المعروضة مأخوذة من واجهة جودة الهواء الحالية.</p>}</div>)}</div></div>}
    {loading&&<div className="loading"><RefreshCw className="spin"/> جارٍ تحديث بيانات الطقس...</div>}
  </main>
}