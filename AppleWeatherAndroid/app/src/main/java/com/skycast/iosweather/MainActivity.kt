package com.skycast.iosweather

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.net.Uri
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

private data class Hour(val time:String,val temp:Float,val rain:Int,val code:Int,val wind:Float)
private data class Day(val date:String,val high:Int,val low:Int,val code:Int,val rain:Int,val sunrise:String,val sunset:String,val uv:Double,val hourlyTemps:List<Float>,val hourlyRain:List<Int>,val hourlyTimes:List<String>)
private data class Weather(val city:String,val lat:Double,val lon:Double,val temp:Int,val feels:Int,val code:Int,val isDay:Boolean,val desc:String,val high:Int,val low:Int,val humidity:Int,val wind:Int,val dir:Int,val gust:Int,val pressure:Int,val visibility:Float,val uv:Double,val sunrise:String,val sunset:String,val aqi:Int,val pm25:Double,val pm10:Double,val ozone:Double,val hours:List<Hour>,val days:List<Day>)

class MainActivity : ComponentActivity() {
    private var weather by mutableStateOf<Weather?>(null)
    private var loading by mutableStateOf(true)
    private var error by mutableStateOf<String?>(null)
    private var alerts by mutableStateOf<List<WeatherAlert>>(emptyList())
    private var lat=34.73
    private var lon=36.71
    private var hasSavedLocation=false
    private val permission=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){ result -> requestNotificationPermission(); if(result[Manifest.permission.ACCESS_FINE_LOCATION]==true || result[Manifest.permission.ACCESS_COARSE_LOCATION]==true) requestLocation() else { if(!hasSavedLocation) error="Location permission denied. Showing the default location."; loadWeather() } }
    private val notificationPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val saved=getSharedPreferences("weather_location",Context.MODE_PRIVATE)
        val savedLat=saved.getString("lat",null)?.toDoubleOrNull()
        val savedLon=saved.getString("lon",null)?.toDoubleOrNull()
        if(savedLat!=null && savedLon!=null){lat=savedLat;lon=savedLon;hasSavedLocation=true}
        setContent { MaterialTheme(colorScheme=darkColorScheme()) { WeatherApp(weather,loading,error,alerts,::refreshWeather,::requestLocation,lat,lon) } }
        WeatherAlertScheduler.schedule(this)
        loadAlerts()
        if(hasSavedLocation) loadWeather()
        requestLocation()
        if(ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED) requestNotificationPermission()
    }
    private fun loadAlerts() { lifecycleScope.launch { val official=runCatching{WeatherAlertSource.fetch()}.getOrDefault(emptyList());val model=runCatching{WeatherHazardSource.fetch(this@MainActivity)}.getOrDefault(emptyList());alerts=official+model } }
    private fun requestNotificationPermission() { if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(this,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
    private fun refreshWeather() {
        val fine=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
        val coarse=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
        if(fine||coarse) requestLocation() else loadWeather()
    }
    private fun requestLocation() {
        val fine=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
        val coarse=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
        if(!fine&&!coarse){permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION));return}
        val manager=getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers=runCatching { manager.getProviders(true) }.getOrDefault(emptyList())
        val last=runCatching { providers.mapNotNull { manager.getLastKnownLocation(it) }.maxByOrNull { it.time } }.getOrNull()
        if(last!=null && System.currentTimeMillis()-last.time<30*60*1000L) {
            lat=last.latitude;lon=last.longitude;saveLocation();loadWeather();return
        }
        loading=true
        error=null
        var received=false
        val listener=object:LocationListener {
            override fun onLocationChanged(location:Location) {
                if(received)return
                received=true
                lat=location.latitude;lon=location.longitude
                saveLocation()
                runCatching { manager.removeUpdates(this) }
                loadWeather()
            }
        }
        var requested=false
        providers.forEach { provider ->
            try { manager.requestLocationUpdates(provider,1000L,0f,listener,mainLooper);requested=true }
            catch (_:SecurityException) {}
            catch (_:Exception) {}
        }
        if(!requested) {
            loading=false
            if(!hasSavedLocation) error="Location is unavailable. Turn on GPS or network location, then try again."
            loadWeather()
        } else {
            loadWeather()
            Handler(mainLooper).postDelayed({
                if(!received){runCatching { manager.removeUpdates(listener) };loading=false;if(!hasSavedLocation)error="Couldn't get your location. Check that GPS and location services are enabled."}
            },20000L)
        }
    }
    private fun saveLocation() {
        hasSavedLocation=true
        getSharedPreferences("weather_location",Context.MODE_PRIVATE).edit().putString("lat",lat.toString()).putString("lon",lon.toString()).apply()
    }
    private fun loadWeather() {
        loading=true;error=null
        val a=lat;val b=lon
        lifecycleScope.launch {
            try {
                weather=withContext(Dispatchers.IO){WeatherApi.fetch(this@MainActivity,a,b)}
                weather?.let { current ->
                    getSharedPreferences("weather_location",Context.MODE_PRIVATE).edit().putString("city",current.city).apply()
                    WeatherStatusNotification.show(this@MainActivity,current.city,current.temp,current.desc)
                }
                loadAlerts()
            }
            catch(e:Exception){error=e.message ?: "Network error. Please try again."}
            finally {loading=false}
        }
    }
}

private object WeatherApi {
    fun fetch(ctx:Context,lat:Double,lon:Double):Weather {
        val url="https://api.open-meteo.com/v1/forecast?latitude="+lat+"&longitude="+lon+
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,is_day,wind_speed_10m,wind_direction_10m,wind_gusts_10m,pressure_msl"+
            "&hourly=temperature_2m,precipitation_probability,weather_code,wind_speed_10m,visibility"+
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,uv_index_max,precipitation_probability_max&forecast_days=10&timezone=auto"
        val c=URL(url).openConnection() as HttpURLConnection
        c.connectTimeout=15000;c.readTimeout=15000
        val root=try{JSONObject(c.inputStream.bufferedReader().use{it.readText()})}finally{c.disconnect()}
        val now=root.getJSONObject("current");val h=root.getJSONObject("hourly");val d=root.getJSONObject("daily")
        val hourTimes=h.getJSONArray("time")
        val startHour=(0 until hourTimes.length()).firstOrNull { hourTimes.getString(it)>=now.optString("time") } ?: 0
        val hours=(startHour until minOf(startHour+24,hourTimes.length())).map{i->Hour(hourTimes.getString(i).substringAfter("T"),h.getJSONArray("temperature_2m").getDouble(i).toFloat(),h.getJSONArray("precipitation_probability").getInt(i),h.getJSONArray("weather_code").getInt(i),h.getJSONArray("wind_speed_10m").getDouble(i).toFloat())}
        val days=(0 until d.getJSONArray("time").length()).map{i->
            val date=d.getJSONArray("time").getString(i)
            val indices=(0 until h.getJSONArray("time").length()).filter{h.getJSONArray("time").getString(it).startsWith(date)}
            Day(date,d.getJSONArray("temperature_2m_max").getDouble(i).toInt(),d.getJSONArray("temperature_2m_min").getDouble(i).toInt(),d.getJSONArray("weather_code").getInt(i),d.getJSONArray("precipitation_probability_max").getInt(i),d.getJSONArray("sunrise").getString(i).substringAfter("T"),d.getJSONArray("sunset").getString(i).substringAfter("T"),d.getJSONArray("uv_index_max").getDouble(i),indices.map{h.getJSONArray("temperature_2m").getDouble(it).toFloat()},indices.map{h.getJSONArray("precipitation_probability").getInt(it)},indices.map{h.getJSONArray("time").getString(it).substringAfter("T")})
        }
        val city=try{@Suppress("DEPRECATION") android.location.Geocoder(ctx,Locale.getDefault()).getFromLocation(lat,lon,1)?.firstOrNull()?.let { it.subLocality ?: it.locality ?: it.subAdminArea ?: it.adminArea } ?: "Your location"}catch(_:Exception){"Your location"}
        val air=runCatching {
            val ac=URL("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=$lat&longitude=$lon&current=european_aqi,pm2_5,pm10,ozone&timezone=auto").openConnection() as HttpURLConnection
            ac.connectTimeout=12000;ac.readTimeout=12000
            try { JSONObject(ac.inputStream.bufferedReader().use{it.readText()}).optJSONObject("current") ?: JSONObject() } finally { ac.disconnect() }
        }.getOrDefault(JSONObject())
        val code=now.getInt("weather_code")
        return Weather(city,lat,lon,now.getDouble("temperature_2m").toInt(),now.getDouble("apparent_temperature").toInt(),code,now.optInt("is_day",1)==1,describe(code),d.getJSONArray("temperature_2m_max").getDouble(0).toInt(),d.getJSONArray("temperature_2m_min").getDouble(0).toInt(),now.getInt("relative_humidity_2m"),now.getDouble("wind_speed_10m").toInt(),now.getInt("wind_direction_10m"),now.optDouble("wind_gusts_10m",0.0).toInt(),now.optDouble("pressure_msl",0.0).toInt(),h.getJSONArray("visibility").optDouble(startHour,10000.0).toFloat()/1000f,d.getJSONArray("uv_index_max").getDouble(0),d.getJSONArray("sunrise").getString(0).substringAfter("T"),d.getJSONArray("sunset").getString(0).substringAfter("T"),air.optDouble("european_aqi",-1.0).toInt(),air.optDouble("pm2_5",-1.0),air.optDouble("pm10",-1.0),air.optDouble("ozone",-1.0),hours,days)
    }
}
private fun describe(c:Int)=when(c){0->"Clear sky";1->"Mainly clear";2->"Partly cloudy";3->"Overcast";45,48->"Fog";in 51..57->"Drizzle";in 61..67->"Rain";in 71..77->"Snow";in 80..82->"Rain showers";in 95..99->"Thunderstorm";else->"Cloudy"}
private fun icon(c:Int)=when(c){0->"☀️";1->"🌤️";2->"⛅";3->"☁️";45,48->"🌫️";in 51..67->"🌧️";in 71..77->"❄️";in 80..82->"🌦️";in 95..99->"⛈️";else->"🌤️"}
private fun weatherIcon(c:Int,isDay:Boolean)=if(!isDay && c in 0..2)"🌙" else icon(c)
private fun direction(d:Int)=listOf("N","NE","E","SE","S","SW","W","NW")[((d+22)/45)%8]
private fun fmt(t:String)=try{SimpleDateFormat("h:mm a",Locale.getDefault()).format(SimpleDateFormat("HH:mm",Locale.US).parse(t)!!)}catch(_:Exception){t}
private fun dayLabel(t:String)=try{SimpleDateFormat("EEE",Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd",Locale.US).parse(t)!!)}catch(_:Exception){t}

@Composable private fun WeatherApp(w:Weather?,loading:Boolean,error:String?,alerts:List<WeatherAlert>,refresh:()->Unit,locate:()->Unit,lat:Double,lon:Double) {
    var map by remember{mutableStateOf(false)}
    if(map){WeatherMap(w,lat,lon){map=false};return}
    if(w==null){Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF173D65),Color(0xFF769BB3)))),contentAlignment=Alignment.Center){Column(horizontalAlignment=Alignment.CenterHorizontally){Text("🌦️",fontSize=64.sp);Text(if(loading)"Loading live weather…" else error ?: "Weather unavailable",color=Color.White);if(!loading)TextButton(onClick=refresh){Text("Retry",color=Color.White)}}};return}
    val colors=when{!w.isDay->listOf(Color(0xFF07162F),Color(0xFF1C3558),Color(0xFF394E6B));w.code==0||w.code==1->listOf(Color(0xFF1764A0),Color(0xFF559BC2),Color(0xFFB8CBD2));w.code in 95..99->listOf(Color(0xFF17263D),Color(0xFF344A66),Color(0xFF718395));w.code in 51..82->listOf(Color(0xFF254C70),Color(0xFF527B99),Color(0xFFAABBC4));else->listOf(Color(0xFF355B7C),Color(0xFF7095AF),Color(0xFFB9C8D0))}
    val anim=rememberInfiniteTransition(label="sky")
    val drift by anim.animateFloat(0f,1f,infiniteRepeatable(tween(9000,easing=LinearEasing),RepeatMode.Reverse),label="drift")
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(colors,androidx.compose.ui.geometry.Offset(0f,drift*700),androidx.compose.ui.geometry.Offset(800f,1000f)))){
        WeatherParticles(w.code)
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
            item{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){Column{Text(w.city,fontSize=27.sp,color=Color.White,fontWeight=FontWeight.Medium);Text("Live weather · Open-Meteo",color=Color.White.copy(.7f),fontSize=12.sp)};Row{IconButton(onClick=locate){Icon(Icons.Default.LocationOn,null,tint=Color.White)};IconButton(onClick={map=true}){Icon(Icons.Default.Map,null,tint=Color.White)};IconButton(onClick=refresh){if(loading) CircularProgressIndicator(modifier=Modifier.size(20.dp),color=Color.White,strokeWidth=2.dp) else Icon(Icons.Default.Refresh,null,tint=Color.White)}}}}
            item{Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){Text(weatherIcon(w.code,w.isDay),fontSize=60.sp);Text(w.temp.toString()+"°",fontSize=94.sp,color=Color.White,fontWeight=FontWeight.Light);Text(w.desc,fontSize=23.sp,color=Color.White);Text("H:"+w.high+"°   L:"+w.low+"°",color=Color.White.copy(.9f))}}
            if(alerts.isNotEmpty()) item { AlertBanner(alerts) }
            item{Hourly(w.hours)}
            item{TenDay(w.days)}
            item{Details(w)}
            item{Text("Forecast by Open-Meteo · Map © OpenStreetMap",color=Color.White.copy(.6f),fontSize=11.sp)}
        }
    }
}

@Composable private fun WeatherParticles(code:Int){
    val transition=rememberInfiniteTransition(label="weather-particles")
    val phase by transition.animateFloat(0f,1f,infiniteRepeatable(tween(2600,easing=LinearEasing)),label="particle-phase")
    Canvas(Modifier.fillMaxSize()){
        if(code in 51..67 || code in 80..82 || code in 95..99){
            repeat(if(code in 95..99)65 else 42){i->
                val x=(i*79f)%size.width
                val y=(i*131f+phase*size.height*1.5f)%size.height
                drawLine(Color.White.copy(if (code in 95..99) 0.18f else 0.13f),androidx.compose.ui.geometry.Offset(x,y),androidx.compose.ui.geometry.Offset(x-4f,y+17f),strokeWidth=1.2.dp.toPx())
            }
        }else if(code in 71..77 || code in 85..86){
            repeat(34){i->
                val x=(i*97f)%size.width
                val y=(i*149f+phase*size.height)%size.height
                drawCircle(Color.White.copy(.45f),radius=(1.5f+(i%3)),center=androidx.compose.ui.geometry.Offset(x,y))
            }
        }else if(code in 2..3){
            repeat(5){i->
                val x=((i*211f+phase*28f)%(size.width+180f))-90f
                val y=100f+(i%3)*95f
                drawCircle(Color.White.copy(0.045f),radius=58.dp.toPx(),center=androidx.compose.ui.geometry.Offset(x,y))
            }
        }
    }
}

@Composable private fun Card(content:@Composable ColumnScope.()->Unit){Column(Modifier.fillMaxWidth().background(Color.White.copy(.15f),RoundedCornerShape(24.dp)).padding(16.dp),content=content)}
@Composable private fun Hourly(hours:List<Hour>){
    var mode by remember{mutableStateOf("Conditions")}
    Card{
        Text("HOURLY FORECAST",color=Color.White.copy(.8f),fontSize=12.sp,fontWeight=FontWeight.Bold)
        Row(Modifier.fillMaxWidth().padding(top=10.dp).background(Color.Black.copy(.14f),CircleShape).padding(3.dp)){
            listOf("Conditions","Precipitation","Wind").forEach{m->TextButton(onClick={mode=m},modifier=Modifier.weight(1f),contentPadding=PaddingValues(2.dp),colors=ButtonDefaults.textButtonColors(containerColor=if(mode==m)Color.White.copy(.22f)else Color.Transparent)){Text(m,fontSize=10.sp,color=Color.White)}}
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top=14.dp),horizontalArrangement=Arrangement.spacedBy(20.dp)){
            hours.forEachIndexed{i,h->Column(horizontalAlignment=Alignment.CenterHorizontally){Text(if(i==0)"Now" else h.time,color=Color.White.copy(.8f),fontSize=12.sp);Text(if(mode=="Wind")"↗" else icon(h.code),fontSize=22.sp,modifier=Modifier.padding(vertical=7.dp));Text(when(mode){"Wind"->h.wind.toInt().toString();"Precipitation"->h.rain.toString()+"%";else->h.temp.toInt().toString()+"°"},color=Color.White,fontSize=16.sp)}}
        }
        Text(when(mode){"Wind"->"Wind speed · km/h";"Precipitation"->"Chance of precipitation";else->"Temperature · °C"},color=Color.White.copy(.7f),fontSize=11.sp,modifier=Modifier.padding(top=10.dp))
        val values=hours.map{when(mode){"Wind"->it.wind;"Precipitation"->it.rain.toFloat();else->it.temp}}
        Graph(values,if(mode=="Precipitation")100f else if(mode=="Wind")60f else null)
    }
}
@Composable private fun TenDay(days:List<Day>){
    var selected by remember{mutableIntStateOf(0)}
    Card{
        Text("10-DAY FORECAST",color=Color.White.copy(.8f),fontSize=12.sp,fontWeight=FontWeight.Bold)
        days.forEachIndexed{i,d->
            Row(Modifier.fillMaxWidth().background(if(selected==i)Color.White.copy(.1f)else Color.Transparent,RoundedCornerShape(10.dp)).padding(vertical=8.dp,horizontal=5.dp),verticalAlignment=Alignment.CenterVertically){
                Text(if(i==0)"Today" else dayLabel(d.date),color=Color.White,modifier=Modifier.weight(1f))
                Text(icon(d.code),modifier=Modifier.width(34.dp),fontSize=19.sp)
                Text(d.low.toString()+"°",color=Color.White.copy(.7f),modifier=Modifier.width(34.dp))
                Box(Modifier.weight(1f).height(5.dp).background(Color.White.copy(.2f),CircleShape)){Box(Modifier.fillMaxWidth(((d.high-d.low).coerceAtLeast(1)/40f).coerceIn(.12f,1f)).fillMaxHeight().background(Brush.horizontalGradient(listOf(Color(0xFF75C9F5),Color(0xFFFFD36A))),CircleShape))}
                Text(d.high.toString()+"°",color=Color.White,modifier=Modifier.width(36.dp))
                TextButton(onClick={selected=i},contentPadding=PaddingValues(0.dp),modifier=Modifier.width(22.dp)){Text("›",color=Color.White,fontSize=20.sp)}
            }
            if(selected==i){
                Column(Modifier.fillMaxWidth().padding(start=4.dp,bottom=10.dp)){
                    Text("Rain "+d.rain+"%  ·  UV "+String.format(Locale.US,"%.1f",d.uv)+"  ·  Sunrise "+fmt(d.sunrise)+"  ·  Sunset "+fmt(d.sunset),color=Color.White.copy(.8f),fontSize=10.sp)
                    Text("Hourly temperature",color=Color.White.copy(.8f),fontSize=11.sp,modifier=Modifier.padding(top=8.dp))
                    Graph(d.hourlyTemps,null)
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top=6.dp),horizontalArrangement=Arrangement.spacedBy(14.dp)){
                        d.hourlyTimes.forEachIndexed{index,time->Column(horizontalAlignment=Alignment.CenterHorizontally){Text(time,color=Color.White.copy(.65f),fontSize=10.sp);Text(d.hourlyTemps.getOrElse(index){0f}.toInt().toString()+"°",color=Color.White,fontSize=12.sp);Text(d.hourlyRain.getOrElse(index){0}.toString()+"%",color=Color(0xFFBCE9FF),fontSize=11.sp)}}
                    }
                }
            }
            if(i<days.lastIndex)HorizontalDivider(color=Color.White.copy(.12f))
        }
    }
}
@Composable private fun Details(w:Weather){
    Card{
        Text("WEATHER DETAILS",color=Color.White.copy(.8f),fontSize=12.sp,fontWeight=FontWeight.Bold)
        Row(Modifier.fillMaxWidth().padding(top=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("FEELS LIKE",w.feels.toString()+"°","Feels like",Modifier.weight(1f));Metric("HUMIDITY",w.humidity.toString()+"%","Relative humidity",Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("WIND",w.wind.toString()+" km/h",direction(w.dir),Modifier.weight(1f));Metric("GUSTS",w.gust.toString()+" km/h","Wind gusts",Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("UV INDEX",String.format(Locale.US,"%.1f",w.uv),uvLabel(w.uv),Modifier.weight(1f));Metric("VISIBILITY",String.format(Locale.US,"%.1f km",w.visibility),"Estimate",Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("PRESSURE",w.pressure.toString()+" hPa","Sea-level",Modifier.weight(1f));Metric("SUNRISE",fmt(w.sunrise),"Local time",Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("SUNSET",fmt(w.sunset),"Local time",Modifier.weight(1f));Metric("DAYLIGHT","☀","Sunrise to sunset",Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("AIR QUALITY",if(w.aqi>=0)w.aqi.toString()+" AQI" else "N/A",aqiLabel(w.aqi),Modifier.weight(1f));Metric("PM2.5",if(w.pm25>=0)String.format(Locale.US,"%.1f µg/m³",w.pm25)else"N/A","Fine particles",Modifier.weight(1f))}
        Row(Modifier.fillMaxWidth().padding(top=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){Metric("PM10",if(w.pm10>=0)String.format(Locale.US,"%.1f µg/m³",w.pm10)else"N/A","Particles",Modifier.weight(1f));Metric("OZONE",if(w.ozone>=0)String.format(Locale.US,"%.1f µg/m³",w.ozone)else"N/A","O₃",Modifier.weight(1f))}
        Spacer(Modifier.height(8.dp))
        SunPath(w)
    }
}
private fun uvLabel(v:Double)=when{v<3->"Low";v<6->"Moderate";v<8->"High";v<11->"Very high";else->"Extreme"}
private fun aqiLabel(v:Int)=when{v<0->"Not available";v<=20->"Good";v<=40->"Fair";v<=60->"Moderate";v<=80->"Poor";v<=100->"Very poor";else->"Extremely poor"}
@Composable private fun AlertBanner(alerts:List<WeatherAlert>){
    var selected by remember{mutableStateOf<WeatherAlert?>(null)}
    val context=androidx.compose.ui.platform.LocalContext.current
    Surface(onClick={selected=alerts.first()},modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(20.dp),color=Color(0xFF9E3D35)){
        Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically){Text("⚠",fontSize=28.sp);Spacer(Modifier.width(12.dp));Column(Modifier.weight(1f)){Text(if(alerts.size==1)"1 alert new" else alerts.size.toString()+" alerts new",color=Color.White,fontWeight=FontWeight.Bold,fontSize=17.sp);Text(alerts.first().title,color=Color.White.copy(.9f),fontSize=12.sp,maxLines=2)};Text("›",color=Color.White,fontSize=26.sp)}
    }
    selected?.let { a->AlertDialog(onDismissRequest={selected=null},title={Text(a.title)},text={Column{Text(a.severity,fontWeight=FontWeight.Bold);Spacer(Modifier.height(8.dp));Text(a.detail.take(1200))}},confirmButton={TextButton(onClick={context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(a.url)))}){Text("Open official alert")}},dismissButton={TextButton(onClick={selected=null}){Text("Close")}})}
}

@Composable private fun SunPath(w:Weather){
    val sunrise=runCatching{java.time.LocalTime.parse(w.sunrise).toSecondOfDay()}.getOrDefault(0)
    val sunset=runCatching{java.time.LocalTime.parse(w.sunset).toSecondOfDay()}.getOrDefault(86400)
    val now=java.time.LocalTime.now().toSecondOfDay()
    val target=((now-sunrise).toFloat()/(sunset-sunrise).coerceAtLeast(1)).coerceIn(0f,1f)
    val progress by animateFloatAsState(targetValue=target,label="sun-position")
    Column(Modifier.fillMaxWidth().padding(top=8.dp)){
        Text("SUNRISE & SUNSET",color=Color.White.copy(.72f),fontSize=11.sp,fontWeight=FontWeight.Bold)
        Canvas(Modifier.fillMaxWidth().height(92.dp).padding(horizontal=8.dp, vertical=6.dp)){
            val path=Path().apply{moveTo(8f,size.height*.86f);cubicTo(size.width*.28f,-size.height*.12f,size.width*.72f,-size.height*.12f,size.width-8f,size.height*.86f)}
            drawPath(path,Color.White.copy(.58f),style=Stroke(width=2.dp.toPx()))
            val x=8f+(size.width-16f)*progress
            val y=size.height*.86f-(kotlin.math.sin(Math.PI*progress).toFloat()*size.height*.72f)
            drawCircle(Color(0xFFFFD56A),11.dp.toPx(),androidx.compose.ui.geometry.Offset(x,y))
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Column{Text("Sunrise",color=Color.White.copy(.65f),fontSize=10.sp);Text(fmt(w.sunrise),color=Color.White,fontSize=14.sp)}
            Column(horizontalAlignment=Alignment.End){Text("Sunset",color=Color.White.copy(.65f),fontSize=10.sp);Text(fmt(w.sunset),color=Color.White,fontSize=14.sp)}
        }
    }
}

@Composable private fun Metric(label:String,value:String,sub:String,modifier:Modifier){Column(modifier.background(Color.White.copy(.09f),RoundedCornerShape(16.dp)).padding(11.dp).heightIn(min=80.dp)){Text(label,color=Color.White.copy(.65f),fontSize=10.sp,fontWeight=FontWeight.Bold);Text(value,color=Color.White,fontSize=18.sp,fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=7.dp));Text(sub,color=Color.White.copy(.65f),fontSize=10.sp)}}
@Composable private fun Graph(values:List<Float>,fixedMax:Float?){if(values.size<2)return;val min=if(fixedMax==null)(values.minOrNull()?:0f)-2 else 0f;val max=fixedMax ?: (values.maxOrNull()?:1f)+2;Canvas(Modifier.fillMaxWidth().height(75.dp).padding(top=10.dp)){val pts=values.mapIndexed{i,v->androidx.compose.ui.geometry.Offset(i*size.width/(values.size-1),size.height-((v-min)/(max-min).coerceAtLeast(1f)).coerceIn(0f,1f)*size.height)};val p=Path().apply{moveTo(pts.first().x,pts.first().y);pts.drop(1).forEach{lineTo(it.x,it.y)}};drawPath(p,Color(0xFFBCE9FF),style=Stroke(3.dp.toPx(),cap=StrokeCap.Round));pts.forEach{drawCircle(Color.White,3.dp.toPx(),it)}}}

@Composable private fun WeatherMap(w:Weather?,lat:Double,lon:Double,close:()->Unit){
    var layer by remember{mutableStateOf("Rain")}
    var searchText by remember{mutableStateOf("")}
    var mapView by remember{mutableStateOf<WebView?>(null)}
    Column(Modifier.fillMaxSize().background(Color(0xFF101C2B))){
        Row(Modifier.fillMaxWidth().padding(8.dp),verticalAlignment=Alignment.CenterVertically){IconButton(onClick=close){Icon(Icons.Default.Close,null,tint=Color.White)};Text("Weather map",fontSize=20.sp,color=Color.White,fontWeight=FontWeight.SemiBold)}
        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp, vertical=5.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(value=searchText,onValueChange={searchText=it},modifier=Modifier.weight(1f),singleLine=true,placeholder={Text("Search city or village")},shape=RoundedCornerShape(14.dp),colors=OutlinedTextFieldDefaults.colors(focusedTextColor=Color.White,unfocusedTextColor=Color.White,cursorColor=Color.White,focusedBorderColor=Color(0xFF5BA8D8),unfocusedBorderColor=Color.White.copy(.45f),focusedPlaceholderColor=Color.White.copy(.55f),unfocusedPlaceholderColor=Color.White.copy(.55f)))
            Button(onClick={val q=searchText.trim();if(q.isNotEmpty())mapView?.evaluateJavascript("window.searchPlace && window.searchPlace(\${JSONObject.quote(q)})",null)},shape=RoundedCornerShape(14.dp),contentPadding=PaddingValues(horizontal=14.dp,vertical=12.dp)){Text("Search")}
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),horizontalArrangement=Arrangement.spacedBy(6.dp)){listOf("Rain","Temperature","Wind").forEach{FilterChip(selected=layer==it,onClick={layer=it},label={Text(it)},colors=FilterChipDefaults.filterChipColors(labelColor=Color.White,selectedLabelColor=Color.White,selectedContainerColor=Color(0xFF376F99))) }}
        AndroidView(modifier=Modifier.weight(1f).fillMaxWidth(),factory={ctx->WebView(ctx).apply{
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.loadsImagesAutomatically=true
            settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            settings.useWideViewPort=true
            settings.loadWithOverviewMode=true
            mapView=this
            webViewClient=object:WebViewClient() {
                override fun onPageFinished(view:WebView,url:String) { view.evaluateJavascript("if(window.map){setTimeout(()=>map.invalidateSize(true),700)}",null) }
            }
            val html="""<!doctype html><html><head><meta name="viewport" content="width=device-width, initial-scale=1"><link rel="stylesheet" href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css" onerror="this.href='https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/leaflet.css'"/>
            <style>html,body{height:100%;width:100%;margin:0;padding:0;overflow:hidden;background:#dce8ef}#map{position:absolute;inset:0;height:100%;width:100%;background:#dce8ef;z-index:1}#timebar{position:absolute;z-index:999;bottom:18px;left:12px;right:12px;background:#17283ddd;color:white;border-radius:12px;padding:10px;font:13px sans-serif;text-align:center}#tempbadge{position:absolute;z-index:1000;top:14px;left:14px;background:#14283bea;color:#fff;border:1px solid #ffffff55;border-radius:14px;padding:9px 13px;font:700 19px sans-serif;box-shadow:0 2px 8px #0004}</style></head>
            <body><div id="map"></div><div id="tempbadge">${w?.temp ?: "--"}°</div><div id="timebar">Loading map engine…</div><script>
            function loadLeaflet(sources,index){
              if(index>=sources.length){document.getElementById('timebar').innerText='Map library unavailable · showing basic map';document.getElementById('map').innerHTML='<iframe title="OpenStreetMap" style="border:0;width:100%;height:100%" src="https://www.openstreetmap.org/export/embed.html?bbox='+($lon-0.5)+','+($lat-0.35)+','+($lon+0.5)+','+($lat+0.35)+'&layer=mapnik&marker=$lat,$lon"></iframe>';return;}
              const script=document.createElement('script');script.src=sources[index];script.onload=initMap;script.onerror=()=>loadLeaflet(sources,index+1);document.head.appendChild(script);
            }
            function initMap(){
            if(!window.L){document.getElementById('timebar').innerText='Map engine unavailable';return;}
            window.map=L.map('map').setView([$lat,$lon],6);
            window.baseTiles=L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:18,attribution:'© OpenStreetMap'}).addTo(map);window.baseTiles.on('tileerror',function(){if(!window.baseFallback){window.baseFallback=true;map.removeLayer(window.baseTiles);window.baseTiles=L.tileLayer('https://{s}.basemaps.cartocdn.com/light_all/{z}/{x}/{y}{r}.png',{maxZoom:18,attribution:'© OpenStreetMap © CARTO'}).addTo(map);}});
            window.locationMarker=L.marker([$lat,$lon],{icon:L.divIcon({className:'',html:'<div style="background:#14283b;color:white;border:2px solid white;border-radius:12px;padding:5px 9px;font:bold 16px sans-serif">${w?.temp ?: "--"}°</div>',iconSize:[54,34],iconAnchor:[27,17]})}).addTo(map).bindPopup('Your location');
            window.activeMode='Rain';window.overlay=null;window.grid=L.layerGroup().addTo(map);window.frames=[];window.frameIndex=0;window.radarTimer=null;
            window.setWeatherLayer=function(mode){
              window.activeMode=mode;
              if(window.radarTimer){clearInterval(window.radarTimer);window.radarTimer=null;}
              if(window.overlay){map.removeLayer(window.overlay);window.overlay=null;}
              window.grid.clearLayers();
              if(mode==='Rain'){
                document.getElementById('timebar').innerText='Live precipitation radar · animating forecast frames';
                fetch('https://api.rainviewer.com/public/weather-maps.json').then(r=>r.json()).then(j=>{
                  window.frames=[...(j.radar.past||[]),...(j.radar.nowcast||[])];
                  if(!window.frames.length){document.getElementById('timebar').innerText='Radar frames are temporarily unavailable';return;}
                  window.frameIndex=0;
                  function drawFrame(){
                    if(window.overlay)map.removeLayer(window.overlay);
                    const f=window.frames[window.frameIndex%window.frames.length];
                    window.overlay=L.tileLayer(j.host+'/v2/radar/'+f.time+'/256/{z}/{x}/{y}/2/1_1.png',{opacity:.68}).addTo(map);
                    const date=new Date(f.time*1000);
                    document.getElementById('timebar').innerText='Precipitation radar · '+date.toLocaleTimeString([], {hour:'2-digit',minute:'2-digit'})+' · Auto animation';
                    window.frameIndex++;
                  }
                  drawFrame();window.radarTimer=setInterval(drawFrame,850);
                }).catch(()=>document.getElementById('timebar').innerText='Radar service unavailable · check connection');
              }else{window.loadWeatherGrid(mode);}
            };
            window.loadWeatherGrid=function(mode){
              window.grid.clearLayers();
              const b=map.getBounds(),south=b.getSouth(),north=b.getNorth(),west=b.getWest(),east=b.getEast();
              const step=Math.max((north-south)/5,(east-west)/5,0.35);
              const lats=[],lons=[];
              for(let y=south;y<=north;y+=step){for(let x=west;x<=east;x+=step){lats.push(Math.max(-85,Math.min(85,y)));lons.push(((x+540)%360)-180);if(lats.length>=36)break;}if(lats.length>=36)break;}
              if(!lats.length)return;
              document.getElementById('timebar').innerText='Loading '+mode.toLowerCase()+' data for this map area…';
              const url='https://api.open-meteo.com/v1/forecast?latitude='+lats.join(',')+'&longitude='+lons.join(',')+'&current=temperature_2m,wind_speed_10m,wind_direction_10m&timezone=auto';
              fetch(url).then(r=>r.json()).then(data=>{
                const rows=Array.isArray(data)?data:[data];let shown=0;
                rows.forEach((v,i)=>{
                  if(!v.current)return;
                  const t=v.current.temperature_2m,s=v.current.wind_speed_10m,d=v.current.wind_direction_10m;
                  const color=mode==='Temperature'?(t<0?'#7664df':t<10?'#399bd9':t<20?'#42b66c':t<30?'#e4bd42':'#e45a45'):(s<10?'#45b76b':s<25?'#e3bd3c':'#df574b');
                  const label=mode==='Temperature'?t+' °C':'Wind '+s+' km/h · '+d+'°';
                  const point=mode==='Wind'
                    ? L.marker([lats[i],lons[i]],{icon:L.divIcon({className:'',html:'<div style="transform:rotate('+d+'deg);color:'+color+';font-size:23px;text-shadow:0 1px 2px #fff">➤</div>',iconSize:[24,24],iconAnchor:[12,12]})}).bindTooltip(label)
                    : L.circleMarker([lats[i],lons[i]],{radius:13,color:color,fillColor:color,fillOpacity:.62,weight:1}).bindTooltip(label);
                  window.grid.addLayer(point);shown++;
                });
                document.getElementById('timebar').innerText=mode+' · live model values · '+shown+' grid points · updates while panning';
              }).catch(()=>document.getElementById('timebar').innerText='Weather layer temporarily unavailable');
            };
            window.searchPlace=function(query){
              document.getElementById('timebar').innerText='Searching for '+query+'…';
              fetch('https://nominatim.openstreetmap.org/search?format=jsonv2&limit=1&q='+encodeURIComponent(query),{headers:{'Accept-Language':'en,ar'}})
                .then(r=>{if(!r.ok)throw new Error('search');return r.json();})
                .then(results=>{
                  if(!results.length){document.getElementById('timebar').innerText='Place not found · try another name';return;}
                  const place=results[0],p=[parseFloat(place.lat),parseFloat(place.lon)];
                  map.setView(p,9);if(window.locationMarker)map.removeLayer(window.locationMarker);
                  window.locationMarker=L.marker(p).addTo(map).bindPopup(place.display_name).openPopup();
                  const u='https://api.open-meteo.com/v1/forecast?latitude='+p[0]+'&longitude='+p[1]+'&current=temperature_2m&timezone=auto';
                  fetch(u).then(r=>r.json()).then(v=>{
                    const temp=Math.round(v.current.temperature_2m);
                    document.getElementById('tempbadge').innerText=temp+'°';
                    window.locationMarker.setIcon(L.divIcon({className:'',html:'<div style="background:#14283b;color:white;border:2px solid white;border-radius:12px;padding:5px 9px;font:bold 16px sans-serif">'+temp+'°</div>',iconSize:[54,34],iconAnchor:[27,17]}));
                    document.getElementById('timebar').innerText=place.display_name+' · '+temp+'°';
                  }).catch(()=>{document.getElementById('timebar').innerText=place.display_name+' · weather temporarily unavailable';});
                  if(window.activeMode!=='Rain')window.loadWeatherGrid(window.activeMode);
                }).catch(()=>document.getElementById('timebar').innerText='Search unavailable · check internet connection');
            };
            let moveTimer=null;map.on('moveend',()=>{if(window.activeMode!=='Rain'){clearTimeout(moveTimer);moveTimer=setTimeout(()=>window.loadWeatherGrid(window.activeMode),500);}});
            window.setWeatherLayer('Rain');
            setTimeout(()=>map.invalidateSize(true),300);
            }
            loadLeaflet(['https://unpkg.com/leaflet@1.9.4/dist/leaflet.js','https://cdn.jsdelivr.net/npm/leaflet@1.9.4/dist/leaflet.js'],0);
            </script></body></html>"""
            loadDataWithBaseURL("https://local.weather/",html,"text/html","UTF-8",null)
        }},update={view->view.evaluateJavascript("if(window.setWeatherLayer){window.setWeatherLayer('$layer')}",null)})
        Text(if(layer=="Rain")"Live global precipitation radar · RainViewer" else "Live gridded "+layer.lowercase(Locale.US)+" layer · Open-Meteo",color=Color.White.copy(.7f),fontSize=12.sp,modifier=Modifier.padding(12.dp))
    }
}
