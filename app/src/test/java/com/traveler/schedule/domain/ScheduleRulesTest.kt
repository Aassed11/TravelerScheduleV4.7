package com.traveler.schedule.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScheduleRulesTest {
    private fun task(id: Long, title: String, due: String, done: Boolean = false) = TaskSnapshot(id, title, due, done)

    @Test
    fun `출발일이 바뀌면 미완료 업무 기한이 같은 일수만큼 이동한다`() {
        val changes = ScheduleRules.planTaskDateChanges(
            old = ScheduleDates("2027-03-20"),
            new = ScheduleDates("2027-03-27"),
            tasks = listOf(
                task(1, "호텔 확정", "2027-03-06"),
                task(2, "보험 가입", "2027-03-17", done = true),
                task(3, "메모용 업무", "")
            )
        )
        assertEquals(listOf(TaskDateChange(1, "2027-03-13")), changes)
    }

    @Test
    fun `발권 시한을 입력하면 항공 발권 업무가 그 날짜로 맞춰진다`() {
        val changes = ScheduleRules.planTaskDateChanges(
            old = ScheduleDates("2027-03-20", ticketDeadline = ""),
            new = ScheduleDates("2027-03-20", ticketDeadline = "2027-03-01"),
            tasks = listOf(task(1, "항공 발권", "2027-03-06"), task(2, "호텔 확정", "2027-03-06"))
        )
        assertEquals(listOf(TaskDateChange(1, "2027-03-01")), changes)
    }

    @Test
    fun `출발일과 발권 시한이 함께 바뀌면 발권 업무는 발권 시한을 따른다`() {
        val changes = ScheduleRules.planTaskDateChanges(
            old = ScheduleDates("2027-03-20", ticketDeadline = "2027-03-01"),
            new = ScheduleDates("2027-04-20", ticketDeadline = "2027-04-02"),
            tasks = listOf(task(1, "항공발권", "2027-03-01"), task(2, "잔금 확인", "2027-03-13"))
        )
        assertEquals(
            listOf(TaskDateChange(1, "2027-04-02"), TaskDateChange(2, "2027-04-13")),
            changes
        )
    }

    @Test
    fun `잔금일을 지우면 잔금 확인 업무는 출발 7일 전으로 돌아간다`() {
        val changes = ScheduleRules.planTaskDateChanges(
            old = ScheduleDates("2027-03-20", balanceDueDate = "2027-03-01"),
            new = ScheduleDates("2027-03-20", balanceDueDate = ""),
            tasks = listOf(task(1, "잔금 확인", "2027-03-01"))
        )
        assertEquals(listOf(TaskDateChange(1, "2027-03-13")), changes)
    }

    @Test
    fun `아무것도 바뀌지 않으면 변경 없음`() {
        val dates = ScheduleDates("2027-03-20", "2027-03-01", "2027-03-10")
        val changes = ScheduleRules.planTaskDateChanges(dates, dates, listOf(task(1, "항공 발권", "2027-03-01")))
        assertTrue(changes.isEmpty())
    }

    @Test
    fun `기한 알림은 3일 전과 당일에 예약되고 지난 날짜와 완료 일정은 제외된다`() {
        val today = LocalDate.of(2027, 3, 1)
        val deadlines = listOf(
            DeadlineReminderPolicy.Deadline("hotel_cancel", "호텔 취소 시한", "2027-03-10"),
            DeadlineReminderPolicy.Deadline("balance", "잔금 지급일", "2027-03-02"),
            DeadlineReminderPolicy.Deadline("passport", "여권 확인일", ""),
            DeadlineReminderPolicy.Deadline("ticket", "항공권 발권 시한", "2027-03-20")
        )
        val plans = DeadlineReminderPolicy.plan(7, "오사카 연수", "확정", trashed = false, deadlines = deadlines, today = today)
        assertEquals(
            listOf("trip_7_hotel_cancel_d3", "trip_7_hotel_cancel_d0", "trip_7_balance_d0"),
            plans.map { it.uniqueName }
        )
        assertEquals(LocalDate.of(2027, 3, 7), plans.first().date)

        assertTrue(DeadlineReminderPolicy.plan(7, "x", "완료", false, deadlines, today).isEmpty())
        assertTrue(DeadlineReminderPolicy.plan(7, "x", "확정", true, deadlines, today).isEmpty())
    }

    @Test
    fun `취소 대상 이름에는 이전 버전 알림 이름도 포함된다`() {
        val names = DeadlineReminderPolicy.allUniqueNames(5)
        assertTrue("trip_5_departure_30" in names)
        assertTrue("trip_5_ticket" in names)
        assertTrue("trip_5_balance_d3" in names)
    }

    @Test
    fun `위젯 요청 코드는 위젯끼리 겹치지 않는다`() {
        val codes = mutableSetOf<Int>()
        for (widgetId in 1..300) {
            val slots = (0..41) + listOf(
                WidgetRequestCodes.SLOT_PREV, WidgetRequestCodes.SLOT_NEXT, WidgetRequestCodes.SLOT_TODAY,
                WidgetRequestCodes.SLOT_MONTH_TITLE, WidgetRequestCodes.SLOT_UPCOMING_HEADER,
                WidgetRequestCodes.SLOT_UPCOMING_EMPTY, WidgetRequestCodes.SLOT_UPCOMING_REFRESH
            ) + (0..4).map { WidgetRequestCodes.SLOT_UPCOMING_ROW_BASE + it }
            slots.forEach { assertTrue(codes.add(WidgetRequestCodes.code(widgetId, it))) }
        }
    }

    @Test
    fun `PIN은 새 형식으로 저장되고 검증된다`() {
        val stored = PinSecurity.hash("1234")
        assertTrue(stored.startsWith("v2:"))
        assertTrue(PinSecurity.verify("1234", stored))
        assertFalse(PinSecurity.verify("1235", stored))
        assertNotEquals(stored, PinSecurity.hash("1234"))
        assertFalse(PinSecurity.isLegacy(stored))
    }

    @Test
    fun `이전 버전 SHA-256 PIN도 검증된다`() {
        val legacy = PinSecurity.legacySha256("0420")
        assertTrue(PinSecurity.isLegacy(legacy))
        assertTrue(PinSecurity.verify("0420", legacy))
        assertFalse(PinSecurity.verify("0421", legacy))
    }

    @Test
    fun `연속 실패하면 대기 시간이 늘어난다`() {
        assertEquals(0L, PinSecurity.lockoutMillis(4))
        assertEquals(30_000L, PinSecurity.lockoutMillis(5))
        assertEquals(60_000L, PinSecurity.lockoutMillis(6))
        assertEquals(15 * 60_000L, PinSecurity.lockoutMillis(30))
        assertTrue(PinSecurity.isValidPin("0007"))
        assertFalse(PinSecurity.isValidPin("12a4"))
    }
}
