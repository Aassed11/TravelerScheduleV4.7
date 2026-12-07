package com.traveler.schedule.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.traveler.schedule.MainActivity
import com.traveler.schedule.R
import com.traveler.schedule.data.AppDatabase

/**
 * 예약된 업무/기한 알림을 표시합니다.
 * 알림 시점에 DB를 다시 확인해서, 그 사이 완료·삭제·취소된 항목은 알리지 않습니다.
 */
class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        const val KEY_TITLE = "title"
        const val KEY_MESSAGE = "message"
        const val KEY_TASK_ID = "task_id"
        const val KEY_SCHEDULE_ID = "schedule_id"
        const val CHANNEL_ID = "traveler_business_reminders"
    }

    override suspend fun doWork(): Result {
        val title = inputData.getString(KEY_TITLE) ?: "TRAVELER 일정관리"
        val message = inputData.getString(KEY_MESSAGE) ?: "확인할 업무가 있습니다."
        val taskId = inputData.getLong(KEY_TASK_ID, -1L)
        var scheduleId = inputData.getLong(KEY_SCHEDULE_ID, -1L)

        val db = AppDatabase.getInstance(applicationContext)
        if (taskId > 0L) {
            val task = db.taskDao().getById(taskId) ?: return Result.success()
            if (task.completed) return Result.success()
            scheduleId = task.scheduleId
        }
        if (scheduleId > 0L) {
            val schedule = db.scheduleDao().getById(scheduleId) ?: return Result.success()
            if (schedule.deletedAt > 0L || schedule.status == "완료" || schedule.status == "취소") {
                return Result.success()
            }
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return Result.success()
        }

        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "여행 업무 알림", NotificationManager.IMPORTANCE_HIGH)
        )

        val notificationId = id.hashCode()
        val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (scheduleId > 0L) putExtra(MainActivity.EXTRA_SCHEDULE_ID, scheduleId)
            putExtra(MainActivity.EXTRA_FROM_NOTIFICATION, true)
        }
        val contentIntent = PendingIntent.getActivity(
            applicationContext,
            notificationId,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFFC43130.toInt())
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId, notification)
        return Result.success()
    }
}
