package com.arudra.attendance.service;

import com.arudra.attendance.config.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Office WiFi verification. A browser cannot read the WiFi name, so the reliable signal is the public IP the request
 * comes from (the office router's address). The Android app can also send the access point's BSSID.
 * With no networks configured nothing is checked.
 */
@Service
public class NetworkService {
    public enum Result { NOT_CONFIGURED, MATCH, MISMATCH }

    public record Net(long id, String name, String cidr, String bssid, boolean active, boolean learned) {}

    private final JdbcClient db;

    public NetworkService(JdbcClient db) {
        this.db = db;
    }

    public List<Net> list() {
        return db.sql("SELECT id, name, cidr, bssid, active, learned FROM office_networks ORDER BY id").query(Net.class).list();
    }

    public Result check(String clientIp, String bssid) {
        List<Net> nets = db.sql("SELECT id, name, cidr, bssid, active, learned FROM office_networks WHERE active = TRUE").query(Net.class).list();
        if (nets.isEmpty()) return Result.NOT_CONFIGURED;
        for (Net n : nets) {
            if (n.cidr() != null && clientIp != null && contains(n.cidr(), clientIp)) return Result.MATCH;
            if (n.bssid() != null && bssid != null && n.bssid().equalsIgnoreCase(bssid.trim())) return Result.MATCH;
        }
        return Result.MISMATCH;
    }

    /**
     * Self-healing office IP. Called only for a punch that passed every other check (inside the geofence with a good GPS fix,
     * face matched, bound phone proved by signature) but came from an IP no network covers. Once two different people are
     * confirmed at the office from the same IP within 48 hours it is added as a learned network. HR can see and delete these;
     * only the newest three are kept.
     */
    public void learn(long employeeId, String ip) {
        if (ip == null || ip.isBlank() || !isPublic(ip.trim())) return;
        ip = ip.trim();
        if (check(ip, null) == Result.MATCH) return;
        Timestamp since = Timestamp.from(Instant.now().minus(48, ChronoUnit.HOURS));
        db.sql("DELETE FROM network_sightings WHERE seen_at < ?").param(Timestamp.from(Instant.now().minus(7, ChronoUnit.DAYS))).update();
        db.sql("INSERT INTO network_sightings (ip, employee_id) VALUES (?, ?)").param(ip).param(employeeId).update();
        Long people = db.sql("SELECT COUNT(DISTINCT employee_id) FROM network_sightings WHERE ip = ? AND seen_at >= ?")
                .param(ip).param(since).query(Long.class).single();
        if (people < 2) return;
        db.sql("INSERT INTO office_networks (name, cidr, learned) VALUES (?, ?, TRUE)")
                .param("Office (auto-learned " + LocalDate.now() + ")").param(ip).update();
        db.sql("DELETE FROM network_sightings WHERE ip = ?").param(ip).update();
        List<Long> learned = db.sql("SELECT id FROM office_networks WHERE learned = TRUE ORDER BY id DESC").query(Long.class).list();
        for (int i = 3; i < learned.size(); i++) delete(learned.get(i));
    }

    /** Not loopback, private (10.x, 172.16-31.x, 192.168.x), link-local or carrier-grade NAT: those say nothing about the office. */
    static boolean isPublic(String ip) {
        try {
            InetAddress a = InetAddress.getByName(ip);
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isSiteLocalAddress() || a.isLinkLocalAddress()) return false;
            byte[] b = a.getAddress();
            if (b.length == 4 && (b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64) return false;   // 100.64.0.0/10
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void add(String name, String cidr, String bssid) {
        if (name == null || name.isBlank()) throw ApiException.bad("name is required");
        String c = cidr == null || cidr.isBlank() ? null : cidr.trim();
        String b = bssid == null || bssid.isBlank() ? null : bssid.trim().toLowerCase();
        if (c == null && b == null) throw ApiException.bad("Give an IP/CIDR or a BSSID");
        if (c != null && !valid(c)) throw ApiException.bad("Invalid IP, range or hostname, for example 203.0.113.7, 203.0.113.0/24 or office.ddns.net");
        db.sql("INSERT INTO office_networks (name, cidr, bssid) VALUES (?,?,?)").param(name.trim()).param(c).param(b).update();
    }

    public void setActive(long id, boolean active) {
        if (db.sql("UPDATE office_networks SET active = ? WHERE id = ?").param(active).param(id).update() == 0) throw ApiException.notFound("Network");
    }

    public void delete(long id) {
        db.sql("DELETE FROM office_networks WHERE id = ?").param(id).update();
    }

    static boolean valid(String cidr) {
        try {
            String[] p = cidr.split("/");
            byte[] a = resolve(p[0])[0].getAddress();
            if (p.length > 2) return false;
            if (p.length == 2) {
                int len = Integer.parseInt(p[1]);
                return len >= 0 && len <= a.length * 8;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private record Cached(InetAddress[] addrs, long at) {}
    private static final Map<String, Cached> DNS = new ConcurrentHashMap<>();
    private static final long DNS_TTL_MS = 60_000;

    /** A literal IP is parsed; a hostname (e.g. the router's dynamic-DNS name) is resolved and cached for a minute. */
    private static InetAddress[] resolve(String host) throws Exception {
        boolean literal = host.indexOf(':') >= 0 || host.matches("[0-9.]+");
        if (literal) return new InetAddress[] { InetAddress.getByName(host) };
        Cached c = DNS.get(host);
        if (c != null && System.currentTimeMillis() - c.at() < DNS_TTL_MS) return c.addrs();
        try {
            InetAddress[] a = InetAddress.getAllByName(host);
            DNS.put(host, new Cached(a, System.currentTimeMillis()));
            return a;
        } catch (Exception e) {
            if (c != null) return c.addrs();   // keep the last known address if DNS is briefly down
            throw e;
        }
    }

    static boolean contains(String cidr, String ip) {
        try {
            String[] p = cidr.split("/");
            byte[] addr = InetAddress.getByName(ip.trim()).getAddress();
            for (InetAddress n : resolve(p[0])) {
                byte[] net = n.getAddress();
                if (net.length != addr.length) continue;
                int bits = p.length == 2 ? Integer.parseInt(p[1]) : net.length * 8;
                boolean same = true;
                for (int i = 0; i < bits && same; i++) {
                    int mask = 0x80 >> (i % 8);
                    same = (net[i / 8] & mask) == (addr[i / 8] & mask);
                }
                if (same) return true;
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }
}
