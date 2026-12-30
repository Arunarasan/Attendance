package com.arudra.attendance.service;

import com.arudra.attendance.config.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.net.InetAddress;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Office WiFi verification. A browser cannot read the WiFi name, so the reliable signal is the public IP the request
 * comes from (the office router's address). The Android app can also send the access point's BSSID.
 * With no networks configured nothing is checked.
 */
@Service
public class NetworkService {
    public enum Result { NOT_CONFIGURED, MATCH, MISMATCH }

    public record Net(long id, String name, String cidr, String bssid, boolean active, boolean learned, LocalDateTime lastSeenAt, boolean expired) {}

    /** A learned IP not confirmed for this long stops counting: the provider may have given it to someone else. */
    static final int LEARNED_DAYS = 3;

    private final JdbcClient db;

    public NetworkService(JdbcClient db) {
        this.db = db;
    }

    public List<Net> list() {
        Timestamp cutoff = Timestamp.from(Instant.now().minus(LEARNED_DAYS, ChronoUnit.DAYS));
        return db.sql("""
                SELECT id, name, cidr, bssid, active, learned, last_seen_at,
                       CASE WHEN learned = TRUE AND (last_seen_at IS NULL OR last_seen_at < ?) THEN TRUE ELSE FALSE END AS expired
                FROM office_networks ORDER BY id""").param(cutoff).query(Net.class).list();
    }

    public Result check(String clientIp, String bssid) {
        List<Net> nets = list().stream().filter(Net::active).toList();
        if (nets.isEmpty()) return Result.NOT_CONFIGURED;
        for (Net n : nets) {
            if (!n.expired() && n.cidr() != null && clientIp != null && contains(n.cidr(), clientIp)) return Result.MATCH;
            if (n.bssid() != null && bssid != null && n.bssid().equalsIgnoreCase(bssid.trim())) return Result.MATCH;
        }
        return Result.MISMATCH;
    }

    /** Whether the phone reports being connected to an access point HR registered. */
    public boolean isOfficeAccessPoint(String bssid) {
        if (bssid == null || bssid.isBlank()) return false;
        return db.sql("SELECT COUNT(*) FROM office_networks WHERE active = TRUE AND LOWER(bssid) = ?")
                .param(bssid.trim().toLowerCase()).query(Integer.class).single() > 0;
    }

    /**
     * Keeps the office's public IP current. Called only for a punch that passed every check from a registered access point,
     * with its traffic going through that WiFi, so the address really is the office's. A new address is added as a learned
     * network; a known one has its last-seen time renewed. HR can see, switch off and delete these; an address HR switched
     * off is left alone. Only the three most recently seen are kept.
     */
    public void learn(String ip) {
        if (ip == null || ip.isBlank() || !isPublic(ip.trim())) return;
        String addr = ip.trim();
        Instant now = Instant.now();
        Net known = null;
        for (Net n : list()) {
            if (n.cidr() == null || !contains(n.cidr(), addr)) continue;
            if (n.learned()) known = n;
            else if (n.active()) return;   // HR's own entry already covers it
        }
        if (known != null) {
            // Renewed at most hourly, so a morning rush does not queue up on one row.
            if (known.active()) db.sql("UPDATE office_networks SET last_seen_at = ? WHERE id = ? AND (last_seen_at IS NULL OR last_seen_at < ?)")
                    .param(Timestamp.from(now)).param(known.id()).param(Timestamp.from(now.minus(1, ChronoUnit.HOURS))).update();
            return;
        }
        db.sql("INSERT INTO office_networks (name, cidr, learned, last_seen_at) VALUES (?, ?, TRUE, ?)")
                .param("Office (auto-learned " + LocalDate.now() + ")").param(learnedRange(addr)).param(Timestamp.from(now)).update();
        List<Long> learned = db.sql("SELECT id FROM office_networks WHERE learned = TRUE AND active = TRUE ORDER BY last_seen_at DESC, id DESC")
                .query(Long.class).list();
        for (int i = 3; i < learned.size(); i++) delete(learned.get(i));
    }

    /** An IPv4 address is shared by the whole office. With IPv6 each phone has its own, so the office is the /64 around it. */
    static String learnedRange(String ip) {
        try {
            byte[] b = InetAddress.getByName(ip).getAddress();
            if (b.length != 16) return ip;
            java.util.Arrays.fill(b, 8, 16, (byte) 0);
            return InetAddress.getByAddress(b).getHostAddress() + "/64";
        } catch (Exception e) {
            return ip;
        }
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

    private record Entry(String name, String cidr, String bssid) {}

    private static Entry checked(String name, String cidr, String bssid) {
        if (name == null || name.isBlank()) throw ApiException.bad("name is required");
        String c = cidr == null || cidr.isBlank() ? null : cidr.trim();
        String b = bssid == null || bssid.isBlank() ? null : bssid.trim().toLowerCase().replace('-', ':');
        if (c == null && b == null) throw ApiException.bad("Give an IP/CIDR or a BSSID");
        if (c != null && !valid(c)) throw ApiException.bad("Invalid IP, range or hostname, for example 203.0.113.7, 203.0.113.0/24 or office.ddns.net");
        if (b != null && !b.matches("([0-9a-f]{2}:){5}[0-9a-f]{2}")) throw ApiException.bad("Invalid BSSID, it looks like aa:bb:cc:dd:ee:ff");
        return new Entry(name.trim(), c, b);
    }

    public void add(String name, String cidr, String bssid) {
        Entry e = checked(name, cidr, bssid);
        db.sql("INSERT INTO office_networks (name, cidr, bssid) VALUES (?,?,?)").param(e.name()).param(e.cidr()).param(e.bssid()).update();
    }

    /**
     * Replaces the name and both addresses; a blank address is removed. A learned network whose address HR changes becomes
     * HR's own, so it no longer expires or gets dropped to make room for newly learned ones.
     */
    public void update(long id, String name, String cidr, String bssid) {
        Entry e = checked(name, cidr, bssid);
        Net old = list().stream().filter(n -> n.id() == id).findFirst().orElseThrow(() -> ApiException.notFound("Network"));
        boolean learned = old.learned() && Objects.equals(old.cidr(), e.cidr()) && Objects.equals(old.bssid(), e.bssid());
        db.sql("UPDATE office_networks SET name = ?, cidr = ?, bssid = ?, learned = ? WHERE id = ?")
                .param(e.name()).param(e.cidr()).param(e.bssid()).param(learned).param(id).update();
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
