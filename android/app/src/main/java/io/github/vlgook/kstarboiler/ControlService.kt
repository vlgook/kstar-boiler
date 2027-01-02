package io.github.vlgook.kstarboiler

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Сервіс автоматики на керуючому телефоні. Тримається на передньому плані (постійне сповіщення),
 * прокидається будильником Android кожні 2–5 хв і точно перед відключенням за графіком.
 */
class ControlService : Service() {
    private val exec = Executors.newSingleThreadExecutor()
    private val queued = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notify.channels(this)
        foreground(Engine.summary(Prefs(this).snap))
        running = this
    }

    private fun foreground(text: String) {
        ServiceCompat.startForeground(this, Notify.ID_SERVICE, Notify.service(this, text),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Prefs(this).controller) {
            cancelAlarm(this)
            Watchdog.cancel(this)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        foreground(Engine.summary(Prefs(this).snap))
        tick()
        return START_STICKY
    }

    /** Один цикл у фоновому потоці під wake lock; потім – наступний будильник. Повторні виклики в черзі зливаються в один. */
    fun tick() {
        if (exec.isShutdown || !queued.compareAndSet(false, true)) return
        val wl = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kstarboiler:tick").apply { acquire(90_000L) }
        try {
            exec.execute {
                queued.set(false)
                try {
                    val s = Engine.cycle(applicationContext, true)
                    if (Prefs(this).controller && running === this) {
                        Notify.updateService(this, Engine.summary(s))
                        scheduleAlarm(this, s.optLong("wake", System.currentTimeMillis() + 3 * 60_000L))
                    }
                } catch (e: Exception) {
                    Prefs(this).addLog("Збій циклу: ${e.message ?: e.javaClass.simpleName}")
                    if (Prefs(this).controller && running === this) {
                        scheduleAlarm(this, System.currentTimeMillis() + 2 * 60_000L)
                    }
                } finally {
                    if (wl.isHeld) wl.release()
                }
            }
        } catch (e: RejectedExecutionException) {
            queued.set(false)
            if (wl.isHeld) wl.release()
        }
    }

    override fun onDestroy() {
        if (running === this) running = null
        exec.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_TICK = "tick"
        const val ACTION_STOP = "stop"
        @Volatile var running: ControlService? = null

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ControlService::class.java).setAction(ACTION_TICK))
            } catch (e: Exception) {
                // Android не дав запустити з фону: спробує сторож WorkManager або відкриття застосунку
                Prefs(ctx).addLog("Не вдалося запустити автоматику у фоні: ${e.javaClass.simpleName}")
            }
            Watchdog.schedule(ctx)
        }

        fun stop(ctx: Context) {
            cancelAlarm(ctx)
            Watchdog.cancel(ctx)
            running?.let {
                ServiceCompat.stopForeground(it, ServiceCompat.STOP_FOREGROUND_REMOVE)
                it.stopSelf()
            }
        }

        private fun pending(ctx: Context) = PendingIntent.getBroadcast(ctx, 1,
            Intent(ctx, TickReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

        fun canExact(ctx: Context) = Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

        fun scheduleAlarm(ctx: Context, at: Long) {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val t = maxOf(at, System.currentTimeMillis() + 10_000L)
            val pi = pending(ctx)
            if (canExact(ctx)) {
                try { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi) }
                catch (e: SecurityException) { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi) }
            } else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi)
            ctx.getSharedPreferences("boiler", Context.MODE_PRIVATE).edit().putLong("alarmAt", t).apply()
        }

        fun cancelAlarm(ctx: Context) = ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx))
    }
}

/** Будильник: якщо сервіс живий – цикл у ньому, інакше запускаємо сервіс. */
class TickReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!Prefs(ctx).controller) return
        val s = ControlService.running
        if (s != null) s.tick() else ControlService.start(ctx)
    }
}

/** Після перезавантаження телефона або оновлення застосунку автоматика стартує сама. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        // приймач відкритий для системи, тож чужий застосунок теж може його викликати: реагуємо лише на події системи
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Prefs(ctx).controller) ControlService.start(ctx)
    }
}

/** Сторож раз на 15 хв: якщо будильник загубився (агресивне енергозбереження), перезапускає автоматику. */
class Watchdog(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val p = Prefs(ctx)
        if (!p.controller) return Result.success()
        val alarmAt = p.p.getLong("alarmAt", 0)
        val lastAt = p.snap.optLong("at", 0)
        val stale = System.currentTimeMillis() - lastAt > (p.pollMin + 10) * 60_000L
        if (ControlService.running == null || stale || alarmAt < System.currentTimeMillis() - 5 * 60_000L) ControlService.start(ctx)
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "boiler-watchdog"

        fun schedule(ctx: Context) {
            val req = PeriodicWorkRequestBuilder<Watchdog>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, req)
        }

        fun cancel(ctx: Context) {
            WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME)
        }
    }
}
