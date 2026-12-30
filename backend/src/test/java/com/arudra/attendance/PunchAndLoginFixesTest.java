package com.arudra.attendance;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.model.M;
import com.arudra.attendance.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Face scans after checking out and at the same moment, the sign-in lockout, and photo requests HR approves late. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.attendance.on-check-fail=FLAG",
        "spring.datasource.url=jdbc:h2:mem:punchlogin;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1"})
class PunchAndLoginFixesTest {
    static final String JPEG = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0, 0});
    static int seq;

    @Autowired TestRestTemplate http;
    @Autowired JdbcClient db;
    @Autowired EmployeeService employees;
    @Autowired KioskService kiosk;
    @Autowired FaceService faces;
    @Autowired TimeService time;
    @Autowired FaceRequestService requests;

    M.EmpView employee() {
        int n = ++seq;
        return employees.create(new EmployeeService.Input("X" + n, "X" + n, "x" + n + "@example.com", "98000000" + (10 + n), "password123",
                null, new BigDecimal("100"), null, null, null, null, null));
    }

    double[] enrolledFace(long id) {
        double[] d = new double[128];
        d[(int) id] = 5;
        faces.enrol(id, List.of(d));
        return d;
    }

    String scan(double[] face) { return kiosk.punchFaceOpen(face, VerificationService.PunchInput.none()).outcome(); }

    void minutesAgo(long id, String column, int minutes) {
        db.sql("UPDATE attendance_sessions SET " + column + " = ? WHERE employee_id = ?").param(LocalDateTime.now().minusMinutes(minutes)).param(id).update();
    }

    int sessions(long id) { return db.sql("SELECT COUNT(*) FROM attendance_sessions WHERE employee_id = ?").param(id).query(Integer.class).single(); }

    @Test
    void scanningAgainRightAfterCheckingOutDoesNotCheckBackIn() {
        long id = employee().id();
        double[] face = enrolledFace(id);
        assertEquals("CHECKED_IN", scan(face));
        minutesAgo(id, "clock_in", 10);
        assertEquals("CHECKED_OUT", scan(face));
        assertEquals("TOO_SOON", scan(face));
        assertEquals(1, sessions(id));
        minutesAgo(id, "clock_out", 5);          // back after a real break
        assertEquals("CHECKED_IN", scan(face));
    }

    @Test
    void choosingCheckInAtTheKioskWorksRightAfterCheckingOut() {
        long id = employee().id();
        double[] face = enrolledFace(id);
        String token = kiosk.pair((String) kiosk.create("Gate", null).get("code"));
        assertEquals("CHECKED_IN", kiosk.punchFace(token, face, "IN").outcome());
        minutesAgo(id, "clock_in", 10);
        assertEquals("CHECKED_OUT", kiosk.punchFace(token, face, "OUT").outcome());
        assertEquals("CHECKED_IN", kiosk.punchFace(token, face, "IN").outcome());
    }

    @Test
    void simultaneousFaceScansCreateOneSession() throws Exception {
        for (int round = 0; round < 5; round++) {
            long id = employee().id();
            double[] face = enrolledFace(id);
            ExecutorService pool = Executors.newFixedThreadPool(8);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<String>> all = new ArrayList<>();
            for (int i = 0; i < 8; i++) all.add(pool.submit(() -> { go.await(); return scan(face); }));
            go.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> f : all) outcomes.add(f.get(30, TimeUnit.SECONDS));
            pool.shutdown();
            assertEquals(1, Collections.frequency(outcomes, "CHECKED_IN"), outcomes.toString());
            assertEquals(1, sessions(id));
        }
    }

    int login(String field, String id, String password) {
        return http.postForEntity("/api/auth/employee-login", Map.of(field, id, "password", password), String.class).getStatusCode().value();
    }

    @Test
    void failuresCountAgainstThePersonHoweverTheIdIsTyped() {
        M.EmpView e = employee(), other = employee();
        String p = e.phone();
        assertEquals(401, login("employeeCode", p, "wrong"));
        assertEquals(401, login("employeeCode", "+91 " + p, "wrong"));
        assertEquals(401, login("employeeCode", p.substring(0, 5) + "-" + p.substring(5), "wrong"));
        assertEquals(401, login("phone", p, "wrong"));
        assertEquals(401, login("employeeCode", e.employeeCode(), "wrong"));
        assertEquals(429, login("employeeCode", p, "password123"));
        assertEquals(429, login("phone", p.substring(0, 3) + " " + p.substring(3), "password123"));
        // signing in with only the phone field no longer shares one count between everybody
        assertEquals(200, login("phone", other.phone(), "password123"));
    }

    @Test
    void photoRequestFailuresCountAgainstThePersonToo() {
        String code = employee().employeeCode();
        List<Integer> got = new ArrayList<>();
        for (int i = 0; i < 6; i++) got.add(http.postForEntity("/api/public/face-request",
                Map.of("employeeCode", " ".repeat(i) + code, "phone", "9111111111", "action", "IN", "photo", JPEG), String.class).getStatusCode().value());
        assertEquals(List.of(401, 401, 401, 401, 401, 429), got);
    }

    final LocalDate yesterday = LocalDate.now().minusDays(1);

    void session(long id, int from, Integer to, String status, String reason) {
        db.sql("INSERT INTO attendance_sessions (employee_id, work_date, clock_in, clock_out, source, verification_method, verified, flagged, flag_reason, approval_status) VALUES (?,?,?,?,'FACE','FACE',?,?,?,?)")
                .param(id).param(yesterday).param(yesterday.atTime(from, 0)).param(to == null ? null : yesterday.atTime(to, 0))
                .param(reason == null).param(reason != null).param(reason).param(status).update();
        time.recompute(id, yesterday);
    }

    long request(M.EmpView e, String action, int hour) {
        long id = requests.submit(e.employeeCode(), null, action, JPEG, VerificationService.PunchInput.none(), false);
        db.sql("UPDATE face_requests SET requested_at = ? WHERE id = ?").param(yesterday.atTime(hour, 0)).param(id).update();
        return id;
    }

    Map<String, Object> stored(long id) {
        return db.sql("SELECT s.approval_status AS status, s.flag_reason AS reason, s.flagged, a.worked_minutes AS minutes FROM attendance_sessions s "
                + "JOIN attendance a ON a.employee_id = s.employee_id AND a.work_date = s.work_date WHERE s.employee_id = ?").param(id).query().singleRow();
    }

    @Test
    void approvingAPhotoCheckOutTheNextDayPaysTheDay() {
        M.EmpView e = employee();
        session(e.id(), 9, null, "APPROVED", null);
        long r = request(e, "OUT", 18);
        time.flagMissedCheckouts();
        assertEquals("PENDING", stored(e.id()).get("status"));
        requests.approve(r, 1);
        Map<String, Object> s = stored(e.id());
        assertEquals("APPROVED", s.get("status"));
        assertNull(s.get("reason"));
        assertEquals(false, s.get("flagged"));
        assertEquals(540, s.get("minutes"));
    }

    @Test
    void aFlaggedCheckInKeepsItsHistoryAndStillNeedsHrIfNeverApproved() {
        M.EmpView waiting = employee();
        session(waiting.id(), 9, null, "PENDING", "Outside HQ");
        requests.approve(request(waiting, "OUT", 18), 1);
        assertEquals("PENDING", stored(waiting.id()).get("status"));

        M.EmpView approved = employee();
        session(approved.id(), 9, null, "APPROVED", "Outside HQ");
        long r = request(approved, "OUT", 18);
        time.flagMissedCheckouts();
        requests.approve(r, 1);
        assertEquals("APPROVED", stored(approved.id()).get("status"));
        assertEquals("Outside HQ", stored(approved.id()).get("reason"));
        assertEquals(true, stored(approved.id()).get("flagged"));
    }

    @Test
    void aPhotoCheckInIsRefusedWhenTheyPunchedAfterIt() {
        M.EmpView e = employee();
        long r = request(e, "IN", 9);
        session(e.id(), 10, 18, "APPROVED", null);
        assertThrows(ApiException.class, () -> requests.approve(r, 1));
        assertEquals(1, sessions(e.id()));
        requests.reject(r, 1);   // still open for HR to reject

        M.EmpView back = employee();
        session(back.id(), 9, 12, "APPROVED", null);
        requests.approve(request(back, "IN", 13), 1);   // a second session after the first is fine
        assertEquals(2, sessions(back.id()));
    }
}
