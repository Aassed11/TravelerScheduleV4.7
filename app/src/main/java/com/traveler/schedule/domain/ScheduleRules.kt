package com.traveler.schedule.domain

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Room 엔티티와 분리된 업무 정보(단위 테스트용). */
data class TaskSnapshot(
    val id: Long,
    val title: String,
    val dueDate: String,
    val completed: Boolean
)

data class TaskDateChange(val taskId: Long, val newDueDate: String)

/** 일정의 날짜 관련 값(출발일·발권 시한·잔금일)만 모은 것. */
data class ScheduleDates(
    val startDate: String,
    val ticketDeadline: String = "",
    val balanceDueDate: String = ""
)

object ScheduleRules {
    /** 새 일정 기본 체크리스트에서 발권/잔금 업무 기한을 정할 때 쓰는 출발일 기준 일수 */
    const val DEFAULT_TICKET_DAYS_BEFORE = 14L
    const val DEFAULT_BALANCE_DAYS_BEFORE = 7L

    fun parseDate(value: String): LocalDate? = runCatching { LocalDate.parse(value.trim()) }.getOrNull()

    fun normalizeTitle(title: String): String = title.trim().replace("\\s+".toRegex(), "").uppercase()

    fun isTicketTask(title: String): Boolean = normalizeTitle(title) == "항공발권"
    fun isBalanceTask(title: String): Boolean = normalizeTitle(title) == "잔금확인"

    /**
     * 일정의 출발일/발권 시한/잔금일이 바뀌었을 때 미완료 업무의 기한을 어떻게 바꿀지 계산합니다.
     *
     * 1. 출발일이 바뀌면 모든 미완료 업무 기한을 같은 일수만큼 이동합니다.
     * 2. 발권 시한을 새로 입력/변경하면 "항공 발권" 업무 기한을 그 날짜로 맞춥니다.
     *    발권 시한을 지우면 새 출발일 14일 전으로 되돌립니다. (잔금일·"잔금 확인"도 같은 규칙, 7일 전)
     * 3. 완료된 업무와 기한이 없는 업무는 건드리지 않습니다.
     */
    fun planTaskDateChanges(
        old: ScheduleDates,
        new: ScheduleDates,
        tasks: List<TaskSnapshot>
    ): List<TaskDateChange> {
        val oldStart = parseDate(old.startDate)
        val newStart = parseDate(new.startDate)
        val delta = if (oldStart != null && newStart != null) ChronoUnit.DAYS.between(oldStart, newStart) else 0L
        val ticketChanged = old.ticketDeadline.trim() != new.ticketDeadline.trim()
        val balanceChanged = old.balanceDueDate.trim() != new.balanceDueDate.trim()

        return tasks.mapNotNull { task ->
            if (task.completed) return@mapNotNull null
            val current = parseDate(task.dueDate)
            var target: LocalDate? = current?.plusDays(delta)

            if (isTicketTask(task.title) && ticketChanged) {
                target = parseDate(new.ticketDeadline) ?: newStart?.minusDays(DEFAULT_TICKET_DAYS_BEFORE) ?: target
            }
            if (isBalanceTask(task.title) && balanceChanged) {
                target = parseDate(new.balanceDueDate) ?: newStart?.minusDays(DEFAULT_BALANCE_DAYS_BEFORE) ?: target
            }

            val newText = target?.toString() ?: return@mapNotNull null
            if (newText == task.dueDate.trim()) null else TaskDateChange(task.id, newText)
        }
    }
}

/**
 * 일정의 주요 기한(호텔 취소·잔금·여권 확인) 알림 계획.
 * 항공 발권은 "항공 발권" 업무 알림이 같은 날짜로 울리므로 중복을 피하려고 여기서 제외합니다.
 */
object DeadlineReminderPolicy {
    data class Deadline(val key: String, val label: String, val date: String)
    data class Plan(val uniqueName: String, val date: LocalDate, val title: String, val message: String)

    val Keys = listOf("hotel_cancel", "balance", "passport")
    /** 기한 3일 전, 당일 */
    val DaysBefore = listOf(3L, 0L)
    private val LegacyKeys = listOf("ticket", "hotel_cancel", "balance", "passport")
    private val LegacyDepartureDays = listOf(30, 14, 7, 3, 1)

    fun uniqueName(scheduleId: Long, key: String, daysBefore: Long) = "trip_${scheduleId}_${key}_d$daysBefore"

    /** 이 일정에 대해 예약되었을 수 있는 모든 기한 알림 이름(이전 버전 이름 포함). 취소할 때 사용합니다. */
    fun allUniqueNames(scheduleId: Long): List<String> =
        LegacyDepartureDays.map { "trip_${scheduleId}_departure_$it" } +
            LegacyKeys.map { "trip_${scheduleId}_$it" } +
            Keys.flatMap { key -> DaysBefore.map { uniqueName(scheduleId, key, it) } }

    fun plan(
        scheduleId: Long,
        scheduleTitle: String,
        status: String,
        trashed: Boolean,
        deadlines: List<Deadline>,
        today: LocalDate
    ): List<Plan> {
        if (scheduleId <= 0L || trashed || status == "완료" || status == "취소") return emptyList()
        return deadlines
            .filter { it.key in Keys }
            .flatMap { deadline ->
                val date = ScheduleRules.parseDate(deadline.date) ?: return@flatMap emptyList()
                DaysBefore.mapNotNull { before ->
                    val notifyDate = date.minusDays(before)
                    if (notifyDate.isBefore(today)) return@mapNotNull null
                    val whenText = if (before == 0L) "오늘" else "${before}일 후"
                    Plan(
                        uniqueName = uniqueName(scheduleId, deadline.key, before),
                        date = notifyDate,
                        title = "${deadline.label} · $scheduleTitle",
                        message = "${deadline.label}이(가) ${whenText}(${deadline.date})입니다."
                    )
                }
            }
    }
}

/** 위젯 PendingIntent 요청 코드. 위젯마다 256개 슬롯을 따로 써서 서로 겹치지 않게 합니다. */
object WidgetRequestCodes {
    const val SLOT_PREV = 200
    const val SLOT_NEXT = 201
    const val SLOT_TODAY = 202
    const val SLOT_MONTH_TITLE = 203
    const val SLOT_UPCOMING_HEADER = 210
    const val SLOT_UPCOMING_EMPTY = 211
    const val SLOT_UPCOMING_REFRESH = 212
    const val SLOT_UPCOMING_ROW_BASE = 220 // 220..224

    /** 월간 위젯 날짜 칸은 0..41 슬롯을 씁니다. */
    fun code(appWidgetId: Int, slot: Int): Int {
        require(slot in 0..255) { "slot out of range: $slot" }
        return appWidgetId * 256 + slot
    }
}
