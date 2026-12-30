package com.arudra.attendance;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import com.arudra.attendance.service.*;
import com.arudra.attendance.service.TimeService.Decision;
import com.arudra.attendance.service.VerificationService.PunchInput;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** A check-in valid for 5 hours, with 15 minutes either side to punch again. The clock is moved by the tests. */
@SpringBootTest(properties = {
        "app.attendance.phone-face-required=false",
        "app.attendance.kiosk-min-gap-seconds=60",
        "spring.datasource.url=jdbc:h2:mem:punchlimit;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1"})
class PunchLimitTest {
    static final LocalDate DAY = LocalDate.of(2026, 12, 1);
    static volatile LocalDateTime now = DAY.atTime(9, 0);

    @TestConfiguration
    static class MovableClock {
        @Bean @Primary Clock testClock() {
            return new Clock() {
                public ZoneId getZone() { return ZoneId.systemDefault(); }
                public Clock withZone(ZoneId z) { return this; }
                public Instant instant() { return now.atZone(getZone()).toInstant(); }
            };
        }
    }

    @Autowired TimeService time;
    @Autowired KioskService kiosk;
    @Autowired FaceService faces;
    @Autowired FaceRequestService requests;
    @Autowired CorrectionService corrections;
    @Autowired GeneralSettingsService general;
    @Autowired JdbcClient db;
    static int seq;
    long emp;

    static final PunchInput IN = PunchInput.none();

    @BeforeEach
    void setup() {
        now = DAY.atTime(9, 0);
        limit(5);
        db.sql("DELETE FROM employee_face_templates").update();
        String code = "PL" + (++seq);
        db.sql("INSERT INTO employees (employee_code, name, email, password_hash, role) VALUES (?,?,?,'x','EMPLOYEE')").param(code).param(code).param(code + "@example.com").update();
        emp = db.sql("SELECT id FROM employees WHERE employee_code = ?").param(code).query(Long.class).single();
    }

    void limit(int hours) { limit(hours, 15); }
    void limit(int hours, int window) {
        general.update(new GeneralSettingsService.Input(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, hours, window));
    }
    void at(int h, int m) { now = DAY.atTime(h, m); }
    M.Session in() { return time.clockIn(emp, IN, Decision.NONE); }
    M.Session out() { return time.clockOut(emp, IN, Decision.NONE); }
    M.Session again() { return time.repunch(emp, IN, Decision.NONE); }
    List<M.Session> sessions() { return time.sessionsFor(emp, DAY, DAY); }
    int paid() { return time.days(emp, DAY, DAY).get(0).workedMinutes(); }

    @Test
    void punchingAgainInTimeLosesNothing() {
        in();
        at(13, 50); M.Session second = again();
        assertEquals(DAY.atTime(18, 50), second.expiresAt());
        at(18, 0); out();
        assertEquals(2, sessions().size());
        assertTrue(sessions().stream().noneMatch(M.Session::flagged));
        assertEquals(9 * 60, paid());
    }

    @Test
    void theFewMinutesAfterTheEndAlsoCount() {
        in();
        at(14, 15); again();
        at(18, 0); out();
        assertEquals(9 * 60, paid());
    }

    @Test
    void missedRepunchEndsAtFiveHoursAndIsUnpaidUntilHrApproves() {
        long id = in().id();
        at(16, 30);                       // nothing ran for hours, for example the server was asleep
        time.expire(emp);
        M.Session s = time.session(id);
        assertEquals(DAY.atTime(14, 0), s.clockOut());
        assertTrue(s.expired());
        assertEquals("PENDING", s.approvalStatus());
        assertEquals("No re-punch by 2:00 PM", s.flagReason());
        assertEquals(0, paid());
        assertTrue(time.pending().stream().anyMatch(p -> p.id() == id));
        time.approve(id, 1);
        assertEquals(5 * 60, paid());
    }

    @Test
    void lateReturnStartsANewPunchAndTheGapIsUnpaid() {
        long first = in().id();
        at(14, 40); in();
        at(18, 0); out();
        assertEquals(200, paid());
        time.approve(first, 1);
        assertEquals(500, paid());
    }

    @Test
    void checkingOutAfterItRanOutExplainsWhyAndDoesNotCheckIn() {
        in();
        at(18, 0);
        ApiException e = assertThrows(ApiException.class, this::out);
        assertTrue(e.getMessage().contains("ended at 2:00 PM"), e.getMessage());
        time.expire(emp);
        assertEquals(1, sessions().size());
    }

    @Test
    void tooEarlyToPunchAgain() {
        in();
        at(13, 0);
        assertTrue(assertThrows(ApiException.class, this::again).getMessage().contains("1:45 PM"));
        assertEquals(1, sessions().size());
    }

    @Test
    void aRunningBreakEndsWithThePunch() {
        long id = in().id();
        at(13, 30); time.startBreak(emp);
        at(15, 0); time.expire(emp);
        time.approve(id, 1);
        assertEquals(30, time.session(id).breakMinutes());
        assertEquals(4 * 60 + 30, paid());
    }

    @Test
    void offByDefaultAndChangesDoNotTouchRunningPunches() {
        limit(0);
        assertNull(in().expiresAt());
        limit(5);
        at(17, 0); time.expire(emp);
        out();
        assertEquals(8 * 60, paid());
        limit(0);
        assertThrows(ApiException.class, () -> limit(1));
        assertThrows(ApiException.class, () -> limit(5, 0));
    }

    @Test
    void switchingTheLimitOffStopsPunchesFromRunningOut() {
        in();
        limit(0);
        at(17, 0); time.expire(emp);
        out();
        assertEquals(8 * 60, paid());
    }

    @Test
    void lateShiftPastMidnightIsClosedAtFiveHours() {
        at(22, 0); long id = in().id();
        now = DAY.plusDays(1).atTime(0, 15); time.flagMissedCheckouts();
        assertEquals("APPROVED", time.session(id).approvalStatus());
        now = DAY.plusDays(1).atTime(3, 16);
        assertTrue(time.overdueEmployees().contains(emp));
        time.expire(emp);
        assertEquals(DAY.plusDays(1).atTime(3, 0), time.session(id).clockOut());
        time.approve(id, 1);
        assertEquals(5 * 60, paid());
    }

    double[] face() {
        double[] d = new double[128];
        Arrays.fill(d, 0.1);
        faces.enrol(emp, List.of(d));
        return d;
    }
    KioskService.PunchResult scan(double[] d, String intent) { return kiosk.punchFaceOpen(d, IN, new Decision(true, "test"), intent); }

    @Test
    void faceScanAsksInsteadOfGuessing() {
        double[] d = face();
        assertEquals(DAY.atTime(14, 0), scan(d, null).validUntil());
        at(13, 50);
        assertEquals("CHOOSE_CONTINUE", scan(d, null).outcome());
        assertEquals(1, sessions().size());
        assertNull(sessions().get(0).clockOut());
        assertEquals("CHECKED_IN", scan(d, "IN").outcome());
        assertEquals(2, sessions().size());
        assertEquals("ALREADY_IN", scan(d, "IN").outcome());
        at(20, 0);                        // the second ran out at 18:50
        assertEquals("CHOOSE_EXPIRED", scan(d, null).outcome());
        assertEquals("EXPIRED", scan(d, "OUT").outcome());
        assertEquals(2, sessions().size());
        assertEquals("CHECKED_IN", scan(d, "IN").outcome());
        assertEquals(3, sessions().size());
    }

    @Test
    void faceScanInTheMiddleStillChecksOut() {
        double[] d = face();
        scan(d, null);
        at(12, 0);
        assertEquals("CHECKED_OUT", scan(d, null).outcome());
    }

    @Test
    void twoRepunchesAtOnceMakeOneNewPunch() throws Exception {
        double[] d = face();
        scan(d, null);
        at(13, 55);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<KioskService.PunchResult>> all = new ArrayList<>();
            for (int i = 0; i < 4; i++) all.add(pool.submit(() -> scan(d, "IN")));
            int done = 0;
            for (var f : all) if ("CHECKED_IN".equals(f.get(20, TimeUnit.SECONDS).outcome())) done++;
            assertEquals(1, done);
        } finally { pool.shutdown(); }
        assertEquals(2, sessions().size());
    }

    long photoRequest(String action) {
        db.sql("INSERT INTO face_requests (employee_id, action, requested_at, photo, context) VALUES (?,?,?,?,'x')").param(emp).param(action).param(now).param(new byte[]{1}).update();
        return db.sql("SELECT MAX(id) FROM face_requests WHERE employee_id = ?").param(emp).query(Long.class).single();
    }

    @Test
    void photoRepunchApprovedLaterDoesNotCountAnyMinuteTwice() {
        in();
        at(13, 55); long r = photoRequest("IN");
        at(15, 0); requests.approve(r, 1);
        at(18, 0); out();
        assertEquals("APPROVED", sessions().get(0).approvalStatus());
        assertEquals(9 * 60, paid());
    }

    @Test
    void photoCheckOutAfterItRanOutNeedsATimeFix() {
        in();
        at(18, 0); long r = photoRequest("OUT");
        assertTrue(assertThrows(ApiException.class, () -> requests.approve(r, 1)).getMessage().contains("Fix a time"));
    }

    @Test
    void employeeCanAskHrToCorrectTheRealLeavingTime() {
        in();
        at(18, 5); time.expire(emp);
        corrections.request(emp, DAY, null, DAY.atTime(18, 0), "Forgot to punch again");
        long c = db.sql("SELECT MAX(id) FROM attendance_correction_requests WHERE employee_id = ?").param(emp).query(Long.class).single();
        corrections.approve(c, 1);
        assertEquals(9 * 60, paid());
    }
}
