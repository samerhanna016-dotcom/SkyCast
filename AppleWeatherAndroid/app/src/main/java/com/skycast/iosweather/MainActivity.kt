package com.skycast.iosweather

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.util.Locale

private data class Hour(val time:String,val temp:Int,val rain:Int,val code:Int)
private data class Day(val date:String,val high:Int,val low:Int,val code:Int)
private data class Weather(
    val city:String,val temp:Int,val feels:Int,val description:String,val high:Int,val low:Int,
    val humidity:Int,val wind:Int,val direction:Int,val uv:Double,val sunrise:String,val sunset:String,
    val hours:List<Hour>,val days:List<Day>
)

class MainActivity : ComponentActivity() {
    private val request = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { loadWeather() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WeatherScreen(null, { loadWeather() }, { requestLocation() }) }
        requestLocation()
    }
    private fun requestLocation() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) {
            request.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        } else loadWeather()
    }
    private fun loadWeather() {
        val loc = lastLocation()
        val lat = loc?.latitude ?: 34.73
        val lon = loc?.longitude ?: 36.71
        val city = if (loc == null) "Homs" else "Your location"
        WeatherApi.load(lat, lon, city) { result ->
            setContent { WeatherScreen(result, { loadWeather() }, { requestLocation() }) }
        }
    }
    private fun lastLocation(): Location? {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (fine != PackageManager.PERMISSION_GRANTED && coarse != PackageManager.PERMISSION_GRANTED) return null
        val manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        return try {
            manager.getProviders(true).mapNotNull { p -> runCatching { manager.getLastKnownLocation(p) }.getOrNull() }.maxByOrNull { it.time }
        } catch (_: Exception) { null }
    }
}

private object WeatherApi {
    suspend fun fetch(lat:Double, lon:Double, city:String):Weather = withContext(Dispatchers.IO) {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m,wind_direction_10m" +
            "&hourly=temperature_2m,precipitation_probability,weather_code" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,sunrise,sunset,uv_index_max&forecast_days=10&timezone=auto"
        val root = JSONObject(URL(url).readText())
        val c = root.getJSONObject("current")
        val h = root.getJSONObject("hourly")
        val d = root.getJSONObject("daily")
        val ht = h.getJSONArray("time"); val hp = h.getJSONArray("temperature_2m")
        val hr = h.getJSONArray("precipitation_probability"); val hc = h.getJSONArray("weather_code")
        val hours = (0 until minOf(24, ht.length())).map { i -> Hour(ht.getString(i).substringAfter("T"), hp.getDouble(i).toInt(), hr.getInt(i), hc.getInt(i)) }
        val dt = d.getJSONArray("time"); val hi = d.getJSONArray("temperature_2m_max")
        val lo = d.getJSONArray("temperature_2m_min"); val dc = d.getJSONArray("weather_code")
        val days = (0 until dt.length()).map { i -> Day(dt.getString(i), hi.getDouble(i).toInt(), lo.getDouble(i).toInt(), dc.getInt(i)) }
        Weather(city,c.getDouble("temperature_2m").toInt(),c.getDouble("apparent_temperature").toInt(),
            describe(c.getInt("weather_code")),hi.getDouble(0).toInt(),lo.getDouble(0).toInt(),
            c.getInt("relative_humidity_2m"),c.getDouble("wind_speed_10m").toInt(),c.getInt("wind_direction_10m"),
            d.getJSONArray("uv_index_max").getDouble(0),d.getJSONArray("sunrise").getString(0).substringAfter("T"),
            d.getJSONArray("sunset").getString(0).substringAfter("T"),hours,days)
    }
    fun load(lat:Double,lon:Double,city:String,done:(Weather?)->Unit) {
        GlobalScope.launch(Dispatchers.Main) { done(runCatching { fetch(lat,lon,city) }.getOrNull()) }
    }
}
private fun describe(code:Int)=when(code) {
    0->"Clear sky"; 1,2->"Mostly clear"; 3->"Cloudy"; 45,48->"Fog"; in 51..57->"Drizzle"
    in 61..67->"Rain"; in 71..77->"Snow"; in 80..82->"Rain showers"; in 95..99->"Thunderstorm"; else->"Weather"
}
private fun emoji(code:Int)=when(code) {
    0,1->"☀️"; 2->"🌤️"; 3->"☁️"; 45,48->"🌫️"; in 51..67->"🌧️"; in 71..77->"❄️"
    in 80..82->"🌦️"; in 95..99->"⛈️"; else->"🌤️"
}
private fun windDirection(deg:Int)=listOf("N","NE","E","SE","S","SW","W","NW")[((deg+22)/45)%8]

@Composable
private fun WeatherScreen(data:Weather?, refresh:()->Unit, location:()->Unit) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF174F86),Color(0xFF347FB0),Color(0xFF9ABBD0))))) {
        if (data == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment=Alignment.CenterHorizontally) {
                Text("🌤️",fontSize=64.sp); Text("Loading live weather…",color=Color.White)
                TextButton(onClick=refresh) { Text("Try again",color=Color.White) }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(20.dp),verticalArrangement=Arrangement.spacedBy(17.dp)) {
                item {
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                        Column { Text(data.city,color=Color.White,fontSize=28.sp,fontWeight=FontWeight.Medium); Text("Live weather",color=Color.White.copy(.75f),fontSize=12.sp) }
                        Row {
                            IconButton(onClick=location) { Icon(Icons.Default.LocationOn,null,tint=Color.White) }
                            IconButton(onClick=refresh) { Icon(Icons.Default.Refresh,null,tint=Color.White) }
                        }
                    }
                }
                item {
                    Column(Modifier.fillMaxWidth().padding(vertical=8.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                        Text(data.temp.toString()+"°",color=Color.White,fontSize=92.sp,fontWeight=FontWeight.Light)
                        Text(data.description,color=Color.White,fontSize=23.sp)
                        Text("H:"+data.high+"°   L:"+data.low+"°",color=Color.White.copy(.9f),fontSize=16.sp)
                    }
                }
                item {
                    Glass { 
                        Text("HOURLY FORECAST",color=Color.White.copy(.85f),fontWeight=FontWeight.Bold,fontSize=12.sp)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top=15.dp),horizontalArrangement=Arrangement.spacedBy(20.dp)) {
                            data.hours.forEachIndexed { i,h ->
                                Column(horizontalAlignment=Alignment.CenterHorizontally) {
                                    Text(if(i==0)"Now" else h.time,color=Color.White.copy(.8f),fontSize=12.sp)
                                    Text(emoji(h.code),fontSize=23.sp,modifier=Modifier.padding(vertical=8.dp))
                                    Text(h.temp.toString()+"°",color=Color.White,fontSize=17.sp)
                                    Text(h.rain.toString()+"%",color=Color(0xFFB9E5FF),fontSize=11.sp)
                                }
                            }
                        }
                    }
                }
                item {
                    Glass {
                        Text("10-DAY FORECAST",color=Color.White.copy(.85f),fontWeight=FontWeight.Bold,fontSize=12.sp)
                        data.days.forEachIndexed { i,d ->
                            Row(Modifier.fillMaxWidth().padding(vertical=9.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text(if(i==0)"Today" else d.date.takeLast(5),color=Color.White,modifier=Modifier.weight(1f))
                                Text(emoji(d.code),fontSize=20.sp,modifier=Modifier.width(38.dp))
                                Text(d.low.toString()+"°",color=Color.White.copy(.7f),modifier=Modifier.width(38.dp))
                                Box(Modifier.weight(1f).height(5.dp).background(Color.White.copy(.2f),RoundedCornerShape(8.dp))) {
                                    Box(Modifier.fillMaxWidth(((d.high-d.low).coerceAtLeast(1)/35f).coerceIn(.12f,1f)).fillMaxHeight().background(Color(0xFFFFD36A),RoundedCornerShape(8.dp)))
                                }
                                Text(d.high.toString()+"°",color=Color.White,modifier=Modifier.width(38.dp))
                            }
                            if(i<data.days.lastIndex) HorizontalDivider(color=Color.White.copy(.15f))
                        }
                    }
                }
                item {
                    Glass {
                        Text("WEATHER DETAILS",color=Color.White.copy(.85f),fontWeight=FontWeight.Bold,fontSize=12.sp)
                        Row(Modifier.fillMaxWidth().padding(top=12.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            Metric("FEELS LIKE",data.feels.toString()+"°","Temperature")
                            Metric("HUMIDITY",data.humidity.toString()+"%","Relative humidity")
                        }
                        Row(Modifier.fillMaxWidth().padding(top=9.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            Metric("WIND",data.wind.toString()+" km/h",windDirection(data.direction))
                            Metric("UV INDEX",String.format(Locale.US,"%.1f",data.uv),"Daily maximum")
                        }
                        Row(Modifier.fillMaxWidth().padding(top=9.dp),horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                            Metric("SUNRISE",data.sunrise,"Local time")
                            Metric("SUNSET",data.sunset,"Local time")
                        }
                    }
                }
                item { Text("Weather data by Open-Meteo",color=Color.White.copy(.65f),fontSize=11.sp) }
            }
        }
    }
}
@Composable private fun Glass(content:@Composable ColumnScope.()->Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White.copy(.16f),RoundedCornerShape(24.dp)).padding(17.dp),content=content)
}
@Composable private fun RowScope.Metric(label:String,value:String,caption:String) {
    Column(Modifier.weight(1f).background(Color.White.copy(.09f),RoundedCornerShape(16.dp)).padding(12.dp)) {
        Text(label,color=Color.White.copy(.65f),fontSize=10.sp,fontWeight=FontWeight.Bold)
        Text(value,color=Color.White,fontSize=21.sp,fontWeight=FontWeight.Medium,modifier=Modifier.padding(top=7.dp))
        Text(caption,color=Color.White.copy(.65f),fontSize=11.sp)
    }
}
