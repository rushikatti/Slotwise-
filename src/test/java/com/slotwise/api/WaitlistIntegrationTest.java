package com.slotwise.api;

import com.slotwise.entity.Resource;
import com.slotwise.entity.Slot;
import com.slotwise.entity.SlotStatus;
import com.slotwise.entity.Tenant;
import com.slotwise.repository.BookingRepository;
import com.slotwise.repository.ResourceRepository;
import com.slotwise.repository.SlotRepository;
import com.slotwise.repository.TenantRepository;
import com.slotwise.repository.UserRepository;
import com.slotwise.repository.WaitlistRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import com.slotwise.TestcontainersConfig;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@Import(TestcontainersConfig.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WaitlistIntegrationTest {

    @Value("${local.server.port}") private int port;

    @Autowired private JsonMapper json;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private ResourceRepository resourceRepository;
    @Autowired private SlotRepository slotRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private WaitlistRepository waitlistRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    private String stamp;
    private LocalDate day;
    private Long tenantId;
    private Long resourceId;
    private Long slotId;

    @BeforeEach
    void createTestData() {
        stamp = String.valueOf(System.nanoTime());
        day = LocalDate.now().plusDays(1);

        Tenant tenant = new Tenant();
        tenant.setName("WL Tenant " + stamp);
        tenant.setSlug("wl-" + stamp);
        tenant = tenantRepository.save(tenant);
        tenantId = tenant.getId();

        Resource resource = new Resource();
        resource.setName("WL Resource");
        resource.setType("ROOM");
        resource.setTenant(tenant);
        resource = resourceRepository.save(resource);
        resourceId = resource.getId();

        Slot slot = new Slot();
        slot.setResource(resource);
        slot.setStartTime(day.atTime(11, 0));
        slot.setEndTime(day.atTime(11, 30));
        slot.setStatus(SlotStatus.AVAILABLE);
        slotId = slotRepository.save(slot).getId();
    }

    @AfterEach
    void removeTestData() {
        waitlistRepository.deleteAll(waitlistRepository.findAll().stream()
                .filter(w -> w.getSlot().getId().equals(slotId))
                .toList());
        bookingRepository.deleteAll(bookingRepository.findAll().stream()
                .filter(b -> b.getSlot().getId().equals(slotId))
                .toList());
        slotRepository.deleteById(slotId);
        resourceRepository.deleteById(resourceId);
        userRepository.deleteAll(userRepository.findAll().stream()
                .filter(u -> u.getTenant() != null && u.getTenant().getId().equals(tenantId))
                .toList());
        tenantRepository.deleteById(tenantId);
    }

    // ---------------------------------------------------------------- tests

    @Test
    void waitlistPromotesCustomersInOrderAsBookingsAreCancelled() throws Exception {
        String a = registerAndLogin("wl-a-" + stamp + "@test.com");
        String b = registerAndLogin("wl-b-" + stamp + "@test.com");
        String c = registerAndLogin("wl-c-" + stamp + "@test.com");

        // while the slot is free there is nothing to wait for
        assertEquals(409, send("POST", "/api/v1/waitlist", Map.of("slotId", slotId), b).statusCode());

        HttpResponse<String> booked = send("POST", "/api/v1/bookings", Map.of("slotId", slotId), a);
        assertEquals(201, booked.statusCode(), booked.body());
        Long bookingA = ((Number) data(booked).get("id")).longValue();

        // the holder cannot queue behind themselves
        assertEquals(409, send("POST", "/api/v1/waitlist", Map.of("slotId", slotId), a).statusCode());

        HttpResponse<String> joinB = send("POST", "/api/v1/waitlist", Map.of("slotId", slotId), b);
        assertEquals(201, joinB.statusCode(), joinB.body());
        assertEquals(1, ((Number) data(joinB).get("position")).intValue());

        HttpResponse<String> joinC = send("POST", "/api/v1/waitlist", Map.of("slotId", slotId), c);
        assertEquals(201, joinC.statusCode(), joinC.body());
        assertEquals(2, ((Number) data(joinC).get("position")).intValue());

        // joining twice is a conflict
        assertEquals(409, send("POST", "/api/v1/waitlist", Map.of("slotId", slotId), b).statusCode());

        // A cancels: B is promoted automatically and the slot stays BOOKED
        assertEquals(200, send("POST", "/api/v1/bookings/" + bookingA + "/cancel", null, a).statusCode());
        assertEquals("BOOKED", slotStatus(a));
        Long bookingB = confirmedBookingId(b);
        assertNotNull(bookingB, "B must now hold a confirmed booking");

        // B cancels: C is promoted
        assertEquals(200, send("POST", "/api/v1/bookings/" + bookingB + "/cancel", null, b).statusCode());
        assertEquals("BOOKED", slotStatus(a));
        Long bookingC = confirmedBookingId(c);
        assertNotNull(bookingC, "C must now hold a confirmed booking");

        // C cancels: nobody is waiting, so the slot is free again
        assertEquals(200, send("POST", "/api/v1/bookings/" + bookingC + "/cancel", null, c).statusCode());
        assertEquals("AVAILABLE", slotStatus(a));
    }

    @Test
    void customerWhoLeavesTheWaitlistIsNotPromoted() throws Exception {
        String a = registerAndLogin("wl-a2-" + stamp + "@test.com");
        String b = registerAndLogin("wl-b2-" + stamp + "@test.com");

        HttpResponse<String> booked = send("POST", "/api/v1/bookings", Map.of("slotId", slotId), a);
        assertEquals(201, booked.statusCode(), booked.body());
        Long bookingA = ((Number) data(booked).get("id")).longValue();

        HttpResponse<String> joinB = send("POST", "/api/v1/waitlist", Map.of("slotId", slotId), b);
        assertEquals(201, joinB.statusCode(), joinB.body());
        Long entryId = ((Number) data(joinB).get("id")).longValue();

        HttpResponse<String> left = send("DELETE", "/api/v1/waitlist/" + entryId, null, b);
        assertEquals(200, left.statusCode(), left.body());
        assertEquals(409, send("DELETE", "/api/v1/waitlist/" + entryId, null, b).statusCode());

        assertEquals(200, send("POST", "/api/v1/bookings/" + bookingA + "/cancel", null, a).statusCode());
        assertEquals("AVAILABLE", slotStatus(a));
    }

    // -------------------------------------------------------------- helpers

    private HttpResponse<String> send(String method, String path, Object body, String token) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            req.header("Authorization", "Bearer " + token);
        }
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        req.method(method, publisher);
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(HttpResponse<String> r) {
        Map<String, Object> envelope = json.readValue(r.body(), Map.class);
        return (Map<String, Object>) envelope.get("data");
    }

    private String registerAndLogin(String email) throws Exception {
        HttpResponse<String> reg = send("POST", "/api/v1/auth/register",
                Map.of("name", "Test User", "email", email, "password", "Pass12345", "tenantId", tenantId), null);
        assertEquals(201, reg.statusCode(), reg.body());
        HttpResponse<String> login = send("POST", "/api/v1/auth/login",
                Map.of("email", email, "password", "Pass12345"), null);
        assertEquals(200, login.statusCode(), login.body());
        return (String) data(login).get("accessToken");
    }

    @SuppressWarnings("unchecked")
    private String slotStatus(String token) throws Exception {
        HttpResponse<String> r = send("GET",
                "/api/v1/resources/" + resourceId + "/slots?date=" + day, null, token);
        assertEquals(200, r.statusCode(), r.body());
        Map<String, Object> envelope = json.readValue(r.body(), Map.class);
        List<Map<String, Object>> slots = (List<Map<String, Object>>) envelope.get("data");
        return slots.stream()
                .filter(s -> ((Number) s.get("id")).longValue() == slotId)
                .map(s -> (String) s.get("status"))
                .findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private Long confirmedBookingId(String token) throws Exception {
        HttpResponse<String> r = send("GET", "/api/v1/bookings?page=0&size=20", null, token);
        assertEquals(200, r.statusCode(), r.body());
        List<Map<String, Object>> items = (List<Map<String, Object>>) data(r).get("items");
        return items.stream()
                .filter(i -> ((Number) i.get("slotId")).longValue() == slotId
                        && "CONFIRMED".equals(i.get("status")))
                .map(i -> ((Number) i.get("id")).longValue())
                .findFirst().orElse(null);
    }
}
