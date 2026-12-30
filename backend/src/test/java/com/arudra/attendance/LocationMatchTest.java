package com.arudra.attendance;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Matching a position to the office locations. Default settings: 20 m extra distance, at most 250 m of GPS error forgiven. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.attendance.on-check-fail=FLAG",
        "app.attendance.phone-face-required=false",
        "spring.datasource.url=jdbc:h2:mem:locmatch;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LocationMatchTest {
    static final double LAT = 12.9716, LNG = 77.5946;

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient db;
    String emp;

    JsonNode call(String url, String bearer, Object body) throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) h.setBearerAuth(bearer);
        ResponseEntity<String> r = http.exchange(url, HttpMethod.POST, new HttpEntity<>(body, h), String.class);
        assertEquals(200, r.getStatusCode().value(), url + " -> " + r.getBody());
        return json.readTree(r.getBody());
    }

    @BeforeAll
    void setup() throws Exception {
        String admin = call("/api/auth/login", null, Map.of("email", "admin@example.com", "password", "ChangeMe123!")).get("token").asText();
        call("/api/hr/employees", admin, Map.of("employeeCode", "G1", "name", "Gia", "email", "gia@example.com",
                "phone", "9000000021", "password", "password123", "deviceBindingMode", "OFF"));
        emp = call("/api/auth/employee-login", null, Map.of("employeeCode", "G1", "phone", "9000000021", "password", "password123")).get("token").asText();
    }

    @BeforeEach
    void oneOffice() {
        db.sql("DELETE FROM attendance_locations").update();
        office("HQ", 0, 100);
    }

    void office(String name, double metersNorth, int radius) {
        db.sql("INSERT INTO attendance_locations (name, latitude, longitude, radius_meters, active) VALUES (?, ?, ?, ?, TRUE)")
                .param(name).param(LAT + metersNorth / 111_195).param(LNG).param(radius).update();
    }

    String punch(double metersNorth, double accuracy) throws Exception {
        String reason = call("/api/me/punch/in", emp, Map.of("lat", LAT + metersNorth / 111_195, "lng", LNG, "accuracy", accuracy)).path("flagReason").asText("");
        call("/api/me/punch/out", emp, Map.of());
        return reason;
    }

    @Test
    void insideALargeSitePassesEvenWithASmallOfficeNearer() throws Exception {
        db.sql("DELETE FROM attendance_locations").update();
        office("Small office", 500, 50);
        office("Factory", 0, 500);
        assertEquals("", punch(300, 10));   // 300 m into the factory's 500 m, 200 m from the small office
    }

    @Test
    void aVagueFixIsNotAcceptedEvenIfItsCentreIsInside() throws Exception {
        String r = punch(0, 2000);
        assertTrue(r.contains("not accurate enough"), r);
        assertFalse(r.contains("Outside"), r);
        assertTrue(punch(1500, 2000).contains("not accurate enough"));
    }

    @Test
    void clearlyOutsideIsStillReportedAsOutside() throws Exception {
        assertTrue(punch(11_000, 2000).contains("Outside HQ"));
        assertTrue(punch(200, 10).contains("Outside HQ"));
    }

    @Test
    void ordinaryGpsErrorIsStillForgiven() throws Exception {
        assertEquals("", punch(110, 10));
        assertEquals("", punch(160, 60));
    }

    @Test
    void forgivingNoGpsErrorDoesNotRejectNormalFixes() throws Exception {
        // HR sets "Most GPS error forgiven" to 0: a normal 30 m fix at the office must still pass
        String admin = call("/api/auth/login", null, Map.of("email", "admin@example.com", "password", "ChangeMe123!")).get("token").asText();
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(admin);
        h.setContentType(MediaType.APPLICATION_JSON);
        try {
            assertEquals(200, http.exchange("/api/hr/general-settings", HttpMethod.PUT, new HttpEntity<>(Map.of("maxAccuracyMarginMeters", 0), h), String.class).getStatusCode().value());
            assertEquals("", punch(0, 30));
            assertTrue(punch(140, 30).contains("Outside HQ"));
        } finally {
            http.exchange("/api/hr/general-settings", HttpMethod.PUT, new HttpEntity<>(Map.of("maxAccuracyMarginMeters", 250), h), String.class);
        }
    }
}
