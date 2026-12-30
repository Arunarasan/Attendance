package com.arudra.attendance;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import com.arudra.attendance.service.*;
import com.arudra.attendance.service.DayRulesService.AttDay;
import com.arudra.attendance.service.DayRulesService.LeaveDay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Joining dates, months that have not started, work on days off, overlapping times and the monthly register. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:payfixes;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1")
class PayrollAndRegisterFixesTest {
    /** 27 working days (Sundays off); from Tuesday the 20th there are 11. */
    static final YearMonth OCT = YearMonth.of(2026, 10);
    static final LocalDate JOINED = OCT.atDay(20);
    static int seq;

    @Autowired JdbcClient db;
    @Autowired EmployeeService employees;
    @Autowired PayrollService payroll;
    @Autowired PolicyService policies;
    @Autowired CalendarService calendar;
    @Autowired ReportService reports;
    @Autowired TimeService time;

    @BeforeEach
    void reset() {
        db.sql("DELETE FROM holidays").update();
        rules(false, "DAYS", 0);
    }

    void rules(boolean lop, String shortfall, int freeOff) {
        db.sql("UPDATE pay_policy SET lop_enabled = ?, shortfall_method = ?, free_off_days = ?, late_count_for_half_day = 0, bonus_min_score = 0").param(lop).param(shortfall).param(freeOff).update();
    }

    M.EmpView employee(String mode, LocalDate joined) {
        int n = ++seq;
        M.EmpView e = employees.create(new EmployeeService.Input("P" + n, "P" + n, "p" + n + "@example.com", "97000000" + (10 + n), "password123",
                null, new BigDecimal("100"), new BigDecimal("27000"), null, null, null, joined));
        policies.setEmpPay(e.id(), mode, BigDecimal.ZERO, true);
        return e;
    }

    void worked(long id, LocalDate from, LocalDate to) {
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) if (d.getDayOfWeek() != DayOfWeek.SUNDAY) session(id, d, 9, 17);
    }

    long session(long id, LocalDate d, int from, int to) {
        db.sql("INSERT INTO attendance_sessions (employee_id, work_date, clock_in, clock_out, source, approval_status) VALUES (?,?,?,?,'MANUAL','APPROVED')")
                .param(id).param(d).param(d.atTime(from, 0)).param(d.atTime(to, 0)).update();
        time.recompute(id, d);
        return db.sql("SELECT MAX(id) FROM attendance_sessions WHERE employee_id = ?").param(id).query(Long.class).single();
    }

    PayrollService.Line pay(M.EmpView e) { return payroll.preview(OCT.toString(), "MONTHLY", e.id()).get(0); }

    static void money(String expected, BigDecimal actual) { assertEquals(new BigDecimal(expected), actual.setScale(2, java.math.RoundingMode.HALF_UP)); }

    // ---------- joined during the month: 1000 a day (27000 / 27) ----------

    @Test
    void aMonthlyJoinerIsPaidTheirPartOfTheMonth() {
        for (Object[] r : new Object[][]{{false, "DAYS"}, {true, "DAYS"}, {false, "HOURS"}}) {
            rules((boolean) r[0], (String) r[1], 0);
            M.EmpView all = employee("MONTHLY", JOINED), some = employee("MONTHLY", JOINED);
            worked(all.id(), JOINED, OCT.atEndOfMonth());
            worked(some.id(), JOINED, OCT.atDay(27));            // 7 of the 11 days
            money("11000.00", pay(all).gross());
            money("7000.00", pay(some).gross());
            assertNull(pay(all).warning());
        }
    }

    @Test
    void allowancesOfAJoinerAreReducedTheSameWay() {
        for (Object[] r : new Object[][]{{false, "DAYS"}, {true, "DAYS"}, {false, "HOURS"}}) {
            rules((boolean) r[0], (String) r[1], 0);
            M.EmpView e = employee("MONTHLY", JOINED);
            policies.setEmpPay(e.id(), "MONTHLY", new BigDecimal("2700"), true);
            worked(e.id(), JOINED, OCT.atEndOfMonth());
            money("1100.00", pay(e).allowances());
            money("12100.00", pay(e).gross());
        }
    }

    @Test
    void aFullMonthStillPaysTheFullSalary() {
        for (Object[] r : new Object[][]{{false, "DAYS"}, {true, "DAYS"}, {false, "HOURS"}}) {
            rules((boolean) r[0], (String) r[1], 0);
            M.EmpView e = employee("MONTHLY", LocalDate.of(2020, 1, 1));
            worked(e.id(), OCT.atDay(1), OCT.atEndOfMonth());
            money("27000.00", pay(e).gross());
        }
    }

    @Test
    void withoutAJoiningDateTheFirstDayInTheAppCountsAndHrIsWarned() {
        M.EmpView e = employee("MONTHLY", null);
        worked(e.id(), JOINED, OCT.atEndOfMonth());
        money("11000.00", pay(e).gross());
        assertTrue(pay(e).warning().contains("2026-10-20"), pay(e).warning());
        employees.update(e.id(), new EmployeeService.Input(null, null, null, null, null, null, null, null, null, null, null, LocalDate.of(2024, 1, 1)), 1);
        assertNull(pay(e).warning());
        money("11000.00", pay(e).gross());       // the days before the 20th are now absences until HR enters them
        worked(e.id(), OCT.atDay(1), OCT.atDay(19));
        money("27000.00", pay(e).gross());
        assertEquals(LocalDate.of(2024, 1, 1), employees.get(e.id()).joinedOn());
    }

    @Test
    void someoneWithoutASalaryIsNotWarnedAbout() {
        M.EmpView e = employee("MONTHLY", null);
        db.sql("UPDATE employees SET base_salary = 0 WHERE id = ?").param(e.id()).update();
        assertNull(pay(e).warning());
    }

    @Test
    void someoneWhoJoinedLaterIsLeftOut() {
        assertTrue(payroll.preview(OCT.toString(), "MONTHLY", employee("MONTHLY", LocalDate.of(2026, 11, 2)).id()).isEmpty());
    }

    @Test
    void holidaysBeforeJoiningAreNotPaid() {
        calendar.addHoliday(OCT.atDay(2), "Before", true);
        calendar.addHoliday(OCT.atDay(22), "After", true);
        PayrollService.Line l = pay(employee("HOURLY", JOINED));
        assertEquals(1, l.holidayDays());
        money("800.00", l.gross());
    }

    @Test
    void aMonthThatHasNotStartedCannotBePaid() {
        String next = YearMonth.now().plusMonths(1).toString();
        assertThrows(ApiException.class, () -> payroll.preview(next, "MONTHLY"));
        assertThrows(ApiException.class, () -> payroll.generate(next, "MONTHLY", 1));
        payroll.preview(YearMonth.now().toString(), "MONTHLY");
    }

    // ---------- half-day leave and working on a day off ----------

    double lop(LeaveDay leave, M.Holiday holiday, int minutes) {
        LocalDate d = LocalDate.of(2026, 11, 2);
        var p = new PolicyService.Policy("SCHEDULED", 0, 0, true, 10, 240, LocalTime.of(9, 0), 10, 0, 40, 25, 20, 15, 0, BigDecimal.ZERO, "DAYS", 1);
        return DayRulesService.evaluate(d, d, 480, p, Set.of(DayOfWeek.SUNDAY), holiday == null ? Map.of() : Map.of(d, holiday),
                leave == null ? Map.of() : Map.of(d, leave), minutes == 0 ? Map.of() : Map.of(d, new AttDay(minutes, LocalTime.of(9, 0))), Map.of()).lopDays();
    }

    @Test
    void halfDayLeaveCoversOnlyHalfTheDay() {
        LeaveDay paid = new LeaveDay(true, true), unpaid = new LeaveDay(false, true);
        assertEquals(0.5, lop(paid, null, 0));
        assertEquals(0, lop(paid, null, 235));       // the other half, inside the 10 minute grace
        assertEquals(0.5, lop(paid, null, 60));
        assertEquals(1, lop(unpaid, null, 0));
        assertEquals(0.5, lop(unpaid, null, 240));
        assertEquals(0, lop(new LeaveDay(true, false), null, 0));
        assertEquals(1, lop(new LeaveDay(false, false), null, 0));
    }

    @Test
    void workingOnAnUnpaidHolidayIsNotLossOfPay() {
        M.Holiday h = new M.Holiday(1, LocalDate.of(2026, 11, 2), "Unpaid", false);
        assertEquals(1, lop(null, h, 0));
        assertEquals(0.5, lop(null, h, 300));
        assertEquals(0, lop(null, h, 480));
    }

    // ---------- overlapping times ----------

    int minutes(long id, LocalDate d) {
        return db.sql("SELECT worked_minutes FROM attendance WHERE employee_id = ? AND work_date = ?").param(id).param(d).query(Integer.class).single();
    }

    @Test
    void aTimeFixCannotOverlapAnotherPunch() {
        long id = employee("HOURLY", null).id();
        LocalDate d = OCT.atDay(6);
        long morning = session(id, d, 9, 13);
        session(id, d, 14, 17);
        assertThrows(ApiException.class, () -> time.applyToSession(morning, d.atTime(9, 0), d.atTime(17, 0), 1));
        assertEquals(7 * 60, minutes(id, d));
        time.applyToSession(morning, d.atTime(8, 0), d.atTime(14, 0), 1);     // touching is fine
        assertEquals(9 * 60, minutes(id, d));
    }

    @Test
    void timeCoveredTwiceIsPaidOnce() {
        long id = employee("HOURLY", null).id();
        LocalDate d = OCT.atDay(7);
        session(id, d, 9, 17);
        session(id, d, 10, 14);
        assertEquals(8 * 60, minutes(id, d));
        session(id, d, 16, 18);
        assertEquals(9 * 60, minutes(id, d));
    }

    // ---------- register ----------

    String marks(ReportService.Line l) {
        StringBuilder b = new StringBuilder();
        for (var c : l.cells()) b.append(c.status());
        return b.toString();
    }

    @Test
    void theRegisterStartsAtTheJoiningDateAndLeaveSkipsDaysOff() {
        calendar.addHoliday(OCT.atDay(28), "Fest", true);
        M.EmpView e = employee("MONTHLY", JOINED);
        worked(e.id(), JOINED, OCT.atDay(22));
        Long type = db.sql("SELECT id FROM leave_types WHERE code = 'CL'").query(Long.class).single();
        db.sql("INSERT INTO leave_requests (employee_id, leave_type_id, start_date, end_date, half_day, days, status) VALUES (?,?,?,?,FALSE,3,'APPROVED')")
                .param(e.id()).param(type).param(OCT.atDay(23)).param(OCT.atDay(26)).update();   // Friday to Monday
        for (Long only : new Long[]{e.id(), null}) {
            ReportService.Line l = reports.month(OCT.toString(), only).employees().stream().filter(x -> x.id() == e.id()).findFirst().orElseThrow();
            assertEquals("B".repeat(19) + "PPP" + "LLWL" + "AHAAA", marks(l));
            assertEquals(3, l.leave());
            assertEquals(4, l.absent());
        }
    }
}
