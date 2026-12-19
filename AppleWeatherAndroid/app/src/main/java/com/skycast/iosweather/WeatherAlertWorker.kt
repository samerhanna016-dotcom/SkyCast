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

object WeatherAlertScheduler {
    fun schedule(context:Context) {
        val request=PeriodicWorkRequestBuilder<WeatherAlertWorker>(15,TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("skycast_weather_alert_monitor",ExistingPeriodicWorkPolicy.KEEP,request)
    }
}

class WeatherAlertWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=try {
        val alerts=WeatherAlertSource.fetch()
        if(alerts.isNotEmpty()) {
            val newest=alerts.first()
            val prefs=applicationContext.getSharedPreferences("weather_alerts",Context.MODE_PRIVATE)
            if(prefs.getString("last_notified_alert",null)!=newest.id) {
                if(notifyWeatherAlert(newest)) prefs.edit().putString("last_notified_alert",newest.id).apply()
            }
        }
        Result.success()
    } catch(_:Exception) { Result.retry() }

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
