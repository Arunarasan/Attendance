package com.arudra.attendance;

import com.arudra.attendance.config.ApiException;
import com.arudra.attendance.service.NetworkService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The office's public IP changes often: it is learned from verified punches on a registered access point, and expires. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "app.attendance.on-check-fail=FLAG",
        "app.attendance.phone-face-required=false",
        "app.trust-proxy=true",
        "spring.datasource.url=jdbc:h2:mem:learnednet;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LearnedNetworkTest {
    static final String AP = "aa:bb:cc:dd:ee:ff";

    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired NetworkService networks;
    @Autowired JdbcClient db;

    String emp;
    KeyPair key;

    JsonNode call(HttpMethod m, String url, String bearer, String ip, Object body) throws Exception {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (bearer != null) h.setBearerAuth(bearer);
        if (ip != null) h.set("X-Forwarded-For", ip);
        ResponseEntity<String> r = http.exchange(url, m, new HttpEntity<>(body, h), String.class);
        assertEquals(200, r.getStatusCode().value(), m + " " + url + " -> " + r.getBody());
        return r.getBody() == null || r.getBody().isBlank() ? null : json.readTree(r.getBody());
    }

    @BeforeAll
    void setup() throws Exception {
        String admin = call(HttpMethod.POST, "/api/auth/login", null, null, Map.of("email", "admin@example.com", "password", "ChangeMe123!")).get("token").asText();
        call(HttpMethod.POST, "/api/hr/employees", admin, null, Map.of("employeeCode", "L1", "name", "Lee", "email", "lee@example.com",
                "phone", "9000000011", "password", "password123", "deviceBindingMode", "SOFT"));
        emp = call(HttpMethod.POST, "/api/auth/employee-login", null, null, Map.of("employeeCode", "L1", "phone", "9000000011", "password", "password123")).get("token").asText();
        db.sql("DELETE FROM attendance_locations").update();
        db.sql("INSERT INTO attendance_locations (name, latitude, longitude, radius_meters, active) VALUES ('Office', 12.9716, 77.5946, 100, TRUE)").update();
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(256);
        key = g.generateKeyPair();
        call(HttpMethod.POST, "/api/me/devices/bind", emp, null, Map.of("publicKey", Base64.getEncoder().encodeToString(key.getPublic().getEncoded()), "label", "p"));
    }

    @BeforeEach
    void onlyTheAccessPoint() {
        db.sql("DELETE FROM office_networks").update();
        networks.add("Office AP", null, AP);
    }

    /** Clocks in then out from the given IP and returns the clock-in's flag reason. */
    String punch(String ip, String bssid, Boolean viaWifi, boolean signed, double lat) throws Exception {
        Map<String, Object> b = new HashMap<>(Map.of("lat", lat, "lng", 77.5946, "accuracy", 10));
        if (bssid != null) b.put("bssid", bssid);
        if (viaWifi != null) b.put("viaWifi", viaWifi);
        if (signed) {
            String nonce = call(HttpMethod.GET, "/api/nonce", emp, null, null).get("nonce").asText();
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(key.getPrivate());
            s.update(nonce.getBytes(StandardCharsets.UTF_8));
            b.put("nonce", nonce);
            b.put("signature", Base64.getEncoder().encodeToString(s.sign()));
        }
        String reason = call(HttpMethod.POST, "/api/me/punch/in", emp, ip, b).path("flagReason").asText("");
        call(HttpMethod.POST, "/api/me/punch/out", emp, null, Map.of());
        return reason;
    }

    List<NetworkService.Net> learned() { return networks.list().stream().filter(NetworkService.Net::learned).toList(); }

    @Test
    void verifiedPunchOnTheAccessPointUpdatesTheOfficeIp() throws Exception {
        assertEquals(NetworkService.Result.MISMATCH, networks.check("8.8.4.4", null));
        assertEquals("", punch("8.8.4.4", AP, true, true, 12.9716));
        assertEquals(NetworkService.Result.MATCH, networks.check("8.8.4.4", null));   // a browser on the same WiFi now passes
        assertEquals("", punch("8.8.4.5", AP, true, true, 12.9716));                  // the provider changed the IP
        assertEquals(NetworkService.Result.MATCH, networks.check("8.8.4.5", null));
        assertEquals(2, learned().size());
    }

    @Test
    void nothingIsLearnedUnlessEveryProofIsThere() throws Exception {
        assertEquals("", punch("8.8.4.4", AP, false, true, 12.9716));       // joined to WiFi, but traffic on mobile data
        assertEquals("", punch("8.8.4.4", AP, null, true, 12.9716));        // older app that does not say
        assertNotEquals("", punch("8.8.4.4", null, true, true, 12.9716));   // access point unknown
        assertNotEquals("", punch("8.8.4.4", "11:22:33:44:55:66", true, true, 12.9716));
        assertNotEquals("", punch("8.8.4.4", AP, true, false, 12.9716));    // phone not proved
        assertNotEquals("", punch("8.8.4.4", AP, true, true, 13.5));        // outside the office
        assertTrue(learned().isEmpty());
    }

    @Test
    void learnedIpExpiresAndIsRenewedWhenSeenAgain() {
        networks.learn("8.8.4.4");
        db.sql("UPDATE office_networks SET last_seen_at = ? WHERE learned = TRUE").param(Timestamp.from(Instant.now().minus(73, ChronoUnit.HOURS))).update();
        assertTrue(learned().get(0).expired());
        assertEquals(NetworkService.Result.MISMATCH, networks.check("8.8.4.4", null));
        networks.learn("8.8.4.4");
        assertEquals(1, learned().size());
        assertEquals(NetworkService.Result.MATCH, networks.check("8.8.4.4", null));
    }

    @Test
    void hrEntriesNeverExpireAndSwitchedOffAddressesStayOff() {
        networks.add("Fixed", "9.9.9.9", null);
        networks.learn("9.9.9.9");
        assertTrue(learned().isEmpty());
        assertEquals(NetworkService.Result.MATCH, networks.check("9.9.9.9", null));

        networks.learn("8.8.4.4");
        networks.setActive(learned().get(0).id(), false);
        networks.learn("8.8.4.4");
        assertEquals(1, learned().size());
        assertEquals(NetworkService.Result.MISMATCH, networks.check("8.8.4.4", null));
    }

    @Test
    void hrCanEditANetwork() throws Exception {
        String admin = call(HttpMethod.POST, "/api/auth/login", null, null, Map.of("email", "admin@example.com", "password", "ChangeMe123!")).get("token").asText();
        long id = networks.list().get(0).id();
        networks.setActive(id, false);
        call(HttpMethod.PUT, "/api/hr/networks/" + id, admin, null, Map.of("name", "New router", "cidr", "9.9.9.9", "bssid", "11-22-33-44-55-AA"));
        NetworkService.Net n = networks.list().get(0);
        assertEquals("New router 9.9.9.9 11:22:33:44:55:aa", n.name() + " " + n.cidr() + " " + n.bssid());
        assertFalse(n.active());                                     // editing does not switch the check back on
        call(HttpMethod.PUT, "/api/hr/networks/" + id, admin, null, Map.of("active", true));
        assertEquals("New router", networks.list().get(0).name());   // and switching it does not change the rest
        assertEquals(NetworkService.Result.MATCH, networks.check("9.9.9.9", null));
        assertEquals(NetworkService.Result.MATCH, networks.check("1.1.1.1", "11:22:33:44:55:aa"));
        assertEquals(NetworkService.Result.MISMATCH, networks.check("1.1.1.1", AP));

        networks.update(id, "New router", "", "11:22:33:44:55:aa");
        assertNull(networks.list().get(0).cidr());
        assertThrows(ApiException.class, () -> networks.update(id, "New router", "", " "));
        assertThrows(ApiException.class, () -> networks.update(id, " ", "9.9.9.9", null));
        assertThrows(ApiException.class, () -> networks.update(id, "New router", null, "not-an-address"));
        assertThrows(ApiException.class, () -> networks.update(-1, "New router", "9.9.9.9", null));
        assertEquals("11:22:33:44:55:aa", networks.list().get(0).bssid());
    }

    @Test
    void aLearnedAddressHrChangesBecomesHrsOwn() {
        networks.learn("8.8.4.4");
        NetworkService.Net n = learned().get(0);
        networks.update(n.id(), "Main office", n.cidr(), n.bssid());
        assertEquals("Main office", learned().get(0).name());        // a new name alone leaves it learned
        networks.update(n.id(), "Main office", "8.8.4.5", null);
        assertTrue(learned().isEmpty());
    }

    @Test
    void keepsThreeSkipsPrivateAndLearnsIpv6AsTheOfficePrefix() {
        networks.learn("192.168.1.5");
        networks.learn("100.70.0.1");
        assertTrue(learned().isEmpty());
        for (String ip : List.of("8.8.4.1", "8.8.4.2", "8.8.4.3")) networks.learn(ip);
        networks.learn("2001:4860:1:2:aaaa::1");
        assertEquals(3, learned().size());
        assertEquals(NetworkService.Result.MISMATCH, networks.check("8.8.4.1", null));
        assertEquals(NetworkService.Result.MATCH, networks.check("2001:4860:1:2:bbbb::9", null));
        assertEquals(NetworkService.Result.MISMATCH, networks.check("2001:4860:1:3::9", null));
    }
}
