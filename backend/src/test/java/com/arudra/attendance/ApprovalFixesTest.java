package com.arudra.attendance;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import com.arudra.attendance.service.CorrectionService;
import com.arudra.attendance.service.TimeService;
import com.arudra.attendance.service.VerificationService.Eval;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Wi-Fi approval, missed check-out and time correction rules. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:approvalfix;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1")
class ApprovalFixesTest {
    @Autowired TimeService time;
    @Autowired CorrectionService corrections;
    @Autowired JdbcClient db;

    private long employee(String code) {
        db.sql("INSERT INTO employees (employee_code, name, email, password_hash, role) VALUES (?,?,?,'x','EMPLOYEE')")
                .param(code).param(code).param(code + "@example.com").update();
        return db.sql("SELECT id FROM employees WHERE employee_code = ?").param(code).query(Long.class).single();
    }

    private static Eval eval(boolean flagged) {
        return new Eval(flagged, flagged ? "Not on the office network" : null, "WIFI", null, null, null, null, null, null, null, List.of());
    }

    private void session(long emp, LocalDate day, String in, String out) {
        db.sql("""
                INSERT INTO attendance_sessions (employee_id, work_date, clock_in, clock_out, source, verification_method, verified, flagged, approval_status)
                VALUES (?,?,?,?,'PORTAL','NONE',TRUE,FALSE,'APPROVED')""")
                .param(emp).param(day).param(day.atTime(java.time.LocalTime.parse(in)))
                .param(out == null ? null : day.atTime(java.time.LocalTime.parse(out))).update();
        time.recompute(emp, day);
    }

    private static LocalDateTime at(LocalDate d, int hour) {
        return d.atTime(hour, 0);
    }

    @Test
    void approvedWifiCheckInStaysApprovedAfterCleanCheckOut() {
        long e = employee("FIX1");
        M.Session in = time.startSession(e, eval(true), "PORTAL", null, null, null);
        time.approve(in.id(), 1);
        assertEquals("APPROVED", time.endSession(time.session(in.id()), eval(false)).approvalStatus());
    }

    @Test
    void failedCheckOutStillNeedsApproval() {
        long e = employee("FIX2");
        M.Session in = time.startSession(e, eval(false), "PORTAL", null, null, null);
        assertEquals("PENDING", time.endSession(in, eval(true)).approvalStatus());
    }

    @Test
    void decidedSessionCannotBeDecidedAgain() {
        long e = employee("FIX3");
        M.Session in = time.startSession(e, eval(true), "PORTAL", null, null, null);
        time.reject(in.id(), 1);
        assertThrows(ApiException.class, () -> time.approve(in.id(), 1));
        assertEquals("REJECTED", time.session(in.id()).approvalStatus());
        assertTrue(time.days(e, in.workDate(), in.workDate()).isEmpty(), "a rejected-only day is not a present day");
    }

    @Test
    void forgottenCheckOutDoesNotBlockTheNextDay() {
        long e = employee("FIX4");
        session(e, time.now().toLocalDate().minusDays(1), "09:00", null);
        assertNull(time.openSession(e));
        ApiException x = assertThrows(ApiException.class, () -> time.endBreak(e));
        assertTrue(x.getMessage().contains("previous day"));
        assertNotNull(time.startSession(e, eval(false), "PORTAL", null, null, null));
    }

    @Test
    void correctionClosesTheLaterOpenSessionAndKeepsTheBreak() {
        long e = employee("FIX5");
        LocalDate d = time.now().toLocalDate().minusDays(2);
        session(e, d, "09:00", "12:00");
        session(e, d, "13:00", null);
        time.applyForDate(e, d, at(d, 9), at(d, 18), 1);
        assertEquals(8 * 60, time.days(e, d, d).get(0).workedMinutes());
        assertTrue(time.sessionsFor(e, d, d).stream().allMatch(s -> s.clockOut() != null));
    }

    @Test
    void correctionRejectsSessionsOutsideTheNewTimes() {
        long e = employee("FIX6");
        LocalDate d = time.now().toLocalDate().minusDays(2);
        session(e, d, "09:00", "12:00");
        session(e, d, "20:00", "21:00");
        time.applyForDate(e, d, at(d, 9), at(d, 18), 1);
        assertEquals(9 * 60, time.days(e, d, d).get(0).workedMinutes());
        assertEquals("REJECTED", time.sessionsFor(e, d, d).get(1).approvalStatus());
    }

    @Test
    void correctionRequestIsCheckedWhenSent() {
        long e = employee("FIX7");
        LocalDate d = time.now().toLocalDate().minusDays(2);
        LocalDate tomorrow = time.now().toLocalDate().plusDays(1);
        assertThrows(ApiException.class, () -> corrections.request(e, tomorrow.minusDays(1), time.now().minusMinutes(1), time.now().plusHours(2), "x"));
        assertThrows(ApiException.class, () -> corrections.request(e, d, at(d.minusDays(1), 9), at(d, 18), "x"));
        session(e, d, "09:00", "12:00");
        session(e, d, "13:00", "17:00");
        corrections.request(e, d, at(d, 9), at(d, 18), "Forgot");
        assertEquals(at(d, 17), corrections.mine(e).get(0).originalOut());
        assertThrows(ApiException.class, () -> corrections.request(e, d, at(d, 9), at(d, 19), "again"));
    }

    @Test
    void checkOutOnlyNeedsAnOpenCheckInAndClosesIt() {
        long e = employee("FIX8");
        LocalDate d = time.now().toLocalDate().minusDays(2);
        assertThrows(ApiException.class, () -> corrections.request(e, d, null, at(d, 18), "x"));
        session(e, d, "09:00", null);
        assertThrows(ApiException.class, () -> corrections.request(e, d, null, at(d, 8), "x"));
        corrections.request(e, d, null, at(d, 18), "Forgot to check out");
        corrections.approve(corrections.mine(e).get(0).id(), 1);
        assertEquals(9 * 60, time.days(e, d, d).get(0).workedMinutes());
        assertThrows(ApiException.class, () -> corrections.request(e, d, null, at(d, 19), "closed already"));
    }

    @Test
    void checkInOnlyMovesTheStartAndLeavesTheCheckOut() {
        long e = employee("FIX9");
        LocalDate d = time.now().toLocalDate().minusDays(2);
        assertThrows(ApiException.class, () -> corrections.request(e, d, at(d, 9), null, "nothing recorded"));
        session(e, d, "10:00", "17:00");
        assertThrows(ApiException.class, () -> corrections.request(e, d, at(d, 18), null, "after check-out"));
        corrections.request(e, d, at(d, 9), null, "Forgot to check in");
        corrections.approve(corrections.mine(e).get(0).id(), 1);
        assertEquals(8 * 60, time.days(e, d, d).get(0).workedMinutes());
    }

    @Test
    void checkInOnlyForTodayOpensASession() {
        long e = employee("FIX10");
        LocalDateTime in = time.now().minusMinutes(1);
        corrections.request(e, in.toLocalDate(), in, null, "Forgot to check in");
        corrections.approve(corrections.mine(e).get(0).id(), 1);
        assertNotNull(time.openSession(e));
    }
}
