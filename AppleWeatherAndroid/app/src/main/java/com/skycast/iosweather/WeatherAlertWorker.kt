package com.skycast.iosweather

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

data class WeatherAlert(val id:String,val title:String,val detail:String,val url:String,val severity:String)

object WeatherAlertSource {
    private const val LIST_URL = "https://climweb.med.gov.sy/وزارة-الطوارئ-وإدارة-الكوارث/"
    private val weatherTerms = listOf("الصقيع","أمواج مرتفعة","ضباب","فيضان","أمطار","مطر","عاصفة","رياح","ثلوج","ثلج","برد","حرارة","موجة حر","جليد","رعد","برق","غبار","عاصفة رملية","تحذير جوي","تنبيه جوي")
    private val excludedTerms = listOf("طريق مغلق","تفجير مخلفات الحرب","إغلاق جسر")

    suspend fun fetch():List<WeatherAlert> = withContext(Dispatchers.IO) {
        val page=org.jsoup.Jsoup.connect(LIST_URL).userAgent("SkyCastWeather/1.0").timeout(20000).get()
        val links=page.select("a[href]").mapNotNull { a ->
            val title=a.text().replace(Regex("\\s+")," ").trim()
            val href=a.absUrl("href")
            val active=title.contains("جاري التنفيذ") || title.contains("مستمر")
            val weather=weatherTerms.any { title.contains(it,true) }
            val excluded=excludedTerms.any { title.contains(it,true) }
            if(href.startsWith("https://climweb.med.gov.sy/") && active && weather && !excluded) title to href else null
        }.distinctBy { it.second }.take(15)
        links.mapNotNull { (listTitle,link) ->
            runCatching {
                val doc=org.jsoup.Jsoup.connect(link).userAgent("SkyCastWeather/1.0").timeout(20000).get()
                val title=doc.selectFirst("h1")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: listTitle
                val body=doc.body().text().replace(Regex("\\s+")," ").trim()
                val start=listOf("وصف الحدث","وصف التنبيه","التفاصيل").firstNotNullOfOrNull { key -> body.indexOf(key).takeIf { it>=0 } }
                val detail=if(start!=null) body.substring(start).take(1800) else body.takeLast(1800)
                val severity=when { body.contains("شدة شديدة") || body.contains("خطورة شديد")->"شديد"; body.contains("شدة معتدلة") || body.contains("خطورة معتدل")->"معتدل"; else->"تنبيه جوي" }
                WeatherAlert(link.hashCode().toString(),title,detail,link,severity)
            }.getOrNull()
        }
    }
}


object WeatherHazardSource {
    suspend fun fetch(context:Context):List<WeatherAlert> = withContext(Dispatchers.IO) {
        val prefs=context.getSharedPreferences("weather_location",Context.MODE_PRIVATE)
        val lat=prefs.getString("lat","34.73") ?: "34.73"
        val lon=prefs.getString("lon","36.71") ?: "36.71"
        val endpoint="https://api.open-meteo.com/v1/forecast?latitude="+lat+"&longitude="+lon+"&current=weather_code,wind_speed_10m,wind_gusts_10m&hourly=precipitation_probability,weather_code,wind_gusts_10m&forecast_days=1&timezone=auto"
        val connection=URL(endpoint).openConnection() as HttpURLConnection
        connection.connectTimeout=15000;connection.readTimeout=15000
        val root=try{JSONObject(connection.inputStream.bufferedReader().use{it.readText()})}finally{connection.disconnect()}
        val current=root.getJSONObject("current")
        val hourly=root.getJSONObject("hourly")
        val times=hourly.getJSONArray("time")
        val start=(0 until times.length()).firstOrNull{times.getString(it)>=current.optString("time")} ?: 0
        val end=minOf(start+6,times.length())
        val maxRain=(start until end).maxOfOrNull{hourly.getJSONArray("precipitation_probability").getInt(it)} ?: 0
        val maxCode=(start until end).maxOfOrNull{hourly.getJSONArray("weather_code").getInt(it)} ?: current.optInt("weather_code",0)
        val maxGust=(start until end).maxOfOrNull{hourly.getJSONArray("wind_gusts_10m").getDouble(it)} ?: current.optDouble("wind_gusts_10m",0.0)
        val code=maxOf(current.optInt("weather_code",0),maxCode)
        val gust=maxOf(current.optDouble("wind_gusts_10m",0.0),maxGust)
        val wind=current.optDouble("wind_speed_10m",0.0)
        val date=SimpleDateFormat("yyyy-MM-dd",Locale.US).format(Date())
        val out=mutableListOf<WeatherAlert>()
        if(code in 95..99) out.add(WeatherAlert("model-thunder-"+date,"عاصفة رعدية متوقعة","تشير بيانات الساعات الست القادمة إلى احتمال عاصفة رعدية في موقعك. تابع التحديثات الرسمية واتخذ الاحتياطات اللازمة.","https://open-meteo.com/","شديد"))
        if(gust>=60.0) out.add(WeatherAlert("model-wind-"+date,"تحذير رياح قوية","سرعة هبات الرياح المتوقعة خلال الساعات القادمة تصل إلى "+gust.toInt()+" كم/ساعة، والرياح الحالية "+wind.toInt()+" كم/ساعة. تجنب الأماكن المكشوفة وثبّت الأشياء القابلة للتطاير.","https://open-meteo.com/",if(gust>=75.0)"شديد" else "معتدل"))
        if(maxRain>=80) out.add(WeatherAlert("model-rain-"+date,"احتمال أمطار غزيرة","احتمال الهطول خلال الساعات القادمة يصل إلى "+maxRain+"%. تابع النشرات المحلية.","https://open-meteo.com/","معتدل"))
        out
    }
}

object WeatherStatusNotification {
    private const val CHANNEL_ID = "weather_status"
    private const val NOTIFICATION_ID = 7101

    fun show(context:Context, city:String, temperature:Int, description:String) {
        if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(context,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return
        val manager=context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26 && manager.getNotificationChannel(CHANNEL_ID)==null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,"Current weather",NotificationManager.IMPORTANCE_LOW).apply {
                this.description="Persistent current weather and temperature"
                setShowBadge(false)
            })
        }
        val intent=Intent(context,MainActivity::class.java).apply { flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val pending=PendingIntent.getActivity(context,NOTIFICATION_ID,intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification=NotificationCompat.Builder(context,CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("$city · $temperature°")
            .setContentText(description)
            .setSubText("Samer Weather")
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setContentIntent(pending)
            .build()
        try { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID,notification) } catch(_:SecurityException) {}
    }
}

object WeatherAlertScheduler {
    fun schedule(context:Context) {
        val request=PeriodicWorkRequestBuilder<WeatherAlertWorker>(15,TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("skycast_weather_alert_monitor",ExistingPeriodicWorkPolicy.KEEP,request)
    }
}

class WeatherAlertWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=try {
        refreshWeatherStatus()
        val alerts=runCatching{WeatherAlertSource.fetch()}.getOrDefault(emptyList())+runCatching{WeatherHazardSource.fetch(applicationContext)}.getOrDefault(emptyList())
        val prefs=applicationContext.getSharedPreferences("weather_alerts",Context.MODE_PRIVATE)
        val notified=(prefs.getStringSet("notified_alert_ids",emptySet()) ?: emptySet()).toMutableSet()
        alerts.filter{it.id !in notified}.forEach{alert->if(notifyWeatherAlert(alert))notified.add(alert.id)}
        prefs.edit().putStringSet("notified_alert_ids",notified).apply()
        Result.success()
    } catch(_:Exception) { Result.retry() }

    private suspend fun refreshWeatherStatus() = withContext(Dispatchers.IO) {
        val prefs=applicationContext.getSharedPreferences("weather_location",Context.MODE_PRIVATE)
        val lat=prefs.getString("lat","34.73") ?: "34.73"
        val lon=prefs.getString("lon","36.71") ?: "36.71"
        val endpoint="https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code&timezone=auto"
        val connection=URL(endpoint).openConnection() as HttpURLConnection
        connection.connectTimeout=12000;connection.readTimeout=12000
        val current=try { JSONObject(connection.inputStream.bufferedReader().use{it.readText()}).getJSONObject("current") } finally { connection.disconnect() }
        val temperature=current.getDouble("temperature_2m").toInt()
        val code=current.optInt("weather_code",3)
        val description=when(code){0->"سماء صافية";1->"صحو غالباً";2->"غائم جزئياً";3->"غائم";45,48->"ضباب";in 51..57->"رذاذ";in 61..67->"أمطار";in 71..77->"ثلوج";in 80..82->"زخات مطر";in 95..99->"عاصفة رعدية";else->"حالة الطقس الحالية"}
        val city=prefs.getString("city","موقعك") ?: "موقعك"
        WeatherStatusNotification.show(applicationContext,city,temperature,description)
    }

    private fun notifyWeatherAlert(alert:WeatherAlert):Boolean {
        val context=applicationContext
        if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(context,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false
        val channelId="weather_alerts"
        val manager=context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if(Build.VERSION.SDK_INT>=26 && manager.getNotificationChannel(channelId)==null) {
            manager.createNotificationChannel(NotificationChannel(channelId,"Weather alerts",NotificationManager.IMPORTANCE_HIGH).apply { description="Official weather warnings from the Syrian meteorological alert portal" })
        }
        val intent=Intent(context,MainActivity::class.java).apply { flags=Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP;putExtra("open_weather_alert",true) }
        val pending=PendingIntent.getActivity(context,alert.id.hashCode(),intent,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification=NotificationCompat.Builder(context,channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("تحذير طقس جديد · " + alert.severity)
            .setContentText(alert.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(alert.title))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setContentIntent(pending).build()
        return try { NotificationManagerCompat.from(context).notify(alert.id.hashCode(),notification); true } catch(_:SecurityException) { false }
    }
}
