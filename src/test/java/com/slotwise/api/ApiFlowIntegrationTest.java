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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Import(TestcontainersConfig.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiFlowIntegrationTest {

    @Value("${local.server.port}") private int port;

    @Autowired private JsonMapper json;
    @Autowired private TenantRepository tenantRepository;
    @Autowired private ResourceRepository resourceRepository;
    @Autowired private SlotRepository slotRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private BookingRepository bookingRepository;

    private final HttpClient http = HttpClient.newHttpClient();

    private String stamp;
    private LocalDate day;
    private Long tenantAId;
    private Long tenantBId;
    private Long resourceId;
    private final List<Long> slotIds = new ArrayList<>();

    @BeforeEach
    void createTestData() {
        stamp = String.valueOf(System.nanoTime());
        day = LocalDate.now().plusDays(1);

        Tenant a = new Tenant();
        a.setName("IT Tenant A " + stamp);
        a.setSlug("it-a-" + stamp);
        a = tenantRepository.save(a);
        tenantAId = a.getId();

        Tenant b = new Tenant();
        b.setName("IT Tenant B " + stamp);
        b.setSlug("it-b-" + stamp);
        b = tenantRepository.save(b);
        tenantBId = b.getId();

        Resource resource = new Resource();
        resource.setName("IT Resource");
        resource.setType("ROOM");
        resource.setTenant(a);
        resource = resourceRepository.save(resource);
        resourceId = resource.getId();

        for (int i = 0; i < 2; i++) {
            Slot slot = new Slot();
            slot.setResource(resource);
            slot.setStartTime(day.atTime(10, 30 * i));
            slot.setEndTime(day.atTime(10, 30 * i).plusMinutes(30));
            slot.setStatus(SlotStatus.AVAILABLE);
            slotIds.add(slotRepository.save(slot).getId());
        }
    }

    @AfterEach
    void removeTestData() {
        bookingRepository.deleteAll(bookingRepository.findAll().stream()
                .filter(bk -> slotIds.contains(bk.getSlot().getId()))
                .toList());
        slotRepository.deleteAllById(slotIds);
        resourceRepository.deleteById(resourceId);
        userRepository.deleteAll(userRepository.findAll().stream()
                .filter(u -> u.getTenant() != null
                        && (u.getTenant().getId().equals(tenantAId) || u.getTenant().getId().equals(tenantBId)))
                .toList());
        tenantRepository.deleteById(tenantAId);
        tenantRepository.deleteById(tenantBId);
    }

    // ---------------------------------------------------------------- tests

    @Test
    void registerLoginAndProtectedAccess() throws Exception {
        String email = "auth-" + stamp + "@test.com";
        String token = registerAndLogin(tenantAId, email);
        assertFalse(token.isBlank(), "login must return a token");

        HttpResponse<String> wrong = send("POST", "/api/v1/auth/login",
                Map.of("email", email, "password", "WrongPassword1"), null);
        assertTrue(wrong.statusCode() >= 400 && wrong.statusCode() < 500,
                "wrong password must be a client error, got " + wrong.statusCode());

        HttpResponse<String> noToken = send("GET", "/api/v1/bookings", null, null);
        assertTrue(noToken.statusCode() == 401 || noToken.statusCode() == 403,
                "no token must be rejected, got " + noToken.statusCode());

        HttpResponse<String> withToken = send("GET", "/api/v1/bookings", null, token);
        assertEquals(200, withToken.statusCode(), withToken.body());
    }

    @Test
    void fullBookingCycleKeepsCacheCorrect() throws Exception {
        Long slot1 = slotIds.get(0);
        String t1 = registerAndLogin(tenantAId, "cust1-" + stamp + "@test.com");
        String t2 = registerAndLogin(tenantAId, "cust2-" + stamp + "@test.com");

        assertEquals("AVAILABLE", slotStatus(t1, slot1));   // also fills the cache

        HttpResponse<String> booked = send("POST", "/api/v1/bookings", Map.of("slotId", slot1), t1);
        assertEquals(201, booked.statusCode(), booked.body());
        Long bookingId = ((Number) data(booked).get("id")).longValue();

        // proves after-commit cache eviction: no waiting for the TTL
        assertEquals("BOOKED", slotStatus(t1, slot1));

        HttpResponse<String> second = send("POST", "/api/v1/bookings", Map.of("slotId", slot1), t2);
        assertEquals(409, second.statusCode(), "booking a taken slot must be a conflict");

        HttpResponse<String> cancelled = send("POST", "/api/v1/bookings/" + bookingId + "/cancel", null, t1);
        assertEquals(200, cancelled.statusCode(), cancelled.body());
        assertEquals("AVAILABLE", slotStatus(t1, slot1));

        HttpResponse<String> rebooked = send("POST", "/api/v1/bookings", Map.of("slotId", slot1), t2);
        assertEquals(201, rebooked.statusCode(), rebooked.body());
    }

    @Test
    void bookingEndpointIsRateLimitedPerUser() throws Exception {
        String token = registerAndLogin(tenantAId, "rate-" + stamp + "@test.com");
        for (int i = 1; i <= 5; i++) {
            HttpResponse<String> r = send("POST", "/api/v1/bookings", Map.of("slotId", 999999999L), token);
            assertEquals(404, r.statusCode(), "attempt " + i + " should pass the limiter and fail on 'slot not found'");
        }
        HttpResponse<String> limited = send("POST", "/api/v1/bookings", Map.of("slotId", 999999999L), token);
        assertEquals(429, limited.statusCode(), limited.body());
        assertTrue(limited.headers().firstValue("Retry-After").isPresent(), "429 must carry Retry-After");
    }

    @Test
    void customerFromAnotherTenantCannotSeeTheResource() throws Exception {
        String other = registerAndLogin(tenantBId, "other-" + stamp + "@test.com");
        HttpResponse<String> r = send("GET",
                "/api/v1/resources/" + resourceId + "/slots?date=" + day, null, other);
        assertEquals(404, r.statusCode(), "another tenant's resource must look like it does not exist");
    }

    @Test
    void customerCannotGenerateSlots() throws Exception {
        String token = registerAndLogin(tenantAId, "role-" + stamp + "@test.com");
        HttpResponse<String> r = send("POST",
                "/api/v1/resources/" + resourceId + "/slots/generate?from=" + day + "&to=" + day, null, token);
        assertEquals(403, r.statusCode(), "owner-only endpoint must reject a customer, got " + r.statusCode());
    }

    // -------------------------------------------------------------- helpers

    private HttpResponse<String> send(String method, String path, Object body, String token) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json");
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body));
        b.method(method, publisher);
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> data(HttpResponse<String> r) {
        Map<String, Object> envelope = json.readValue(r.body(), Map.class);
        return (Map<String, Object>) envelope.get("data");
    }

    private String registerAndLogin(Long tenantId, String email) throws Exception {
        HttpResponse<String> reg = send("POST", "/api/v1/auth/register",
                Map.of("name", "Test User", "email", email, "password", "Pass12345", "tenantId", tenantId), null);
        assertEquals(201, reg.statusCode(), reg.body());
        HttpResponse<String> login = send("POST", "/api/v1/auth/login",
                Map.of("email", email, "password", "Pass12345"), null);
        assertEquals(200, login.statusCode(), login.body());
        return (String) data(login).get("accessToken");
    }

    @SuppressWarnings("unchecked")
    private String slotStatus(String token, Long slotId) throws Exception {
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
}