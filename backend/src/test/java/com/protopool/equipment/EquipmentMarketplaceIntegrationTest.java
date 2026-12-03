package com.protopool.equipment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.user.model.AccountStatus;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class EquipmentMarketplaceIntegrationTest {

    @TempDir
    static Path tempUploadDir;

    @DynamicPropertySource
    static void overrideUploadDir(DynamicPropertyRegistry registry) {
        registry.add("protopool.upload-directory", () -> tempUploadDir.toAbsolutePath().toString());
    }

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository userRepository;
    @Autowired private Categories categories;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper json;

    @Test
    void publicCategoriesAndBrowseAreAccessibleAnonymously() throws Exception {
        mvc.perform(get("/api/v1/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data", hasSize(12)));

        mvc.perform(get("/api/v1/equipment"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.items").isArray())
                .andExpect(jsonPath("$.data.page").value(0));
    }

    @Test
    void anonymousCallersCannotManageEquipmentOrWishlist() throws Exception {
        mvc.perform(get("/api/v1/owner/equipment")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/owner/equipment").with(csrf())
                        .contentType(APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/wishlist")).andExpect(status().isUnauthorized());
        mvc.perform(put("/api/v1/wishlist/1").with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(delete("/api/v1/wishlist/1").with(csrf())).andExpect(status().isUnauthorized());
    }

    @Test
    void onlyVerifiedActiveOwnersAndClubAdminsCanManageEquipment() throws Exception {
        long categoryId = anyCategoryId();
        String payload = listingJson("STM32 Nucleo Board", categoryId, "GOOD", "Lab Block A", 2, "120.00", null);

        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User admin = createUser(Role.PLATFORM_ADMIN, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User pendingOwner = createUser(Role.OWNER, VerificationStatus.PENDING, AccountStatus.ACTIVE);
        User rejectedClub = createUser(Role.CLUB_ADMIN, VerificationStatus.REJECTED, AccountStatus.ACTIVE);
        User suspendedOwner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.SUSPENDED);
        User verifiedOwner = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User verifiedClub = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        mvc.perform(get("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(student)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(student))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(admin))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(pendingOwner)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(pendingOwner))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(rejectedClub))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(suspendedOwner)))
                .andExpect(status().isUnauthorized());

        mvc.perform(post("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(verifiedOwner))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.verifiedOwner").value(true));

        mvc.perform(post("/api/v1/owner/equipment").header(AUTHORIZATION, bearer(verifiedClub))
                        .contentType(APPLICATION_JSON).content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.verifiedOwner").value(true));
    }

    @Test
    void verifiedOwnerCanManageOwnListingWithOptimisticLockingAndImageUpload() throws Exception {
        long categoryId = anyCategoryId();
        User ownerA = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User ownerB = createUser(Role.OWNER, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        String tokenA = bearer(ownerA);
        String tokenB = bearer(ownerB);

        String createPayload = json.writeValueAsString(Map.ofEntries(
                Map.entry("name", "RPLIDAR A1M8"),
                Map.entry("categoryId", categoryId),
                Map.entry("brand", "   "),
                Map.entry("model", "A1M8"),
                Map.entry("description", "360 degree 2D laser range scanner for SLAM robotics."),
                Map.entry("location", "Robotics Lab 204"),
                Map.entry("quantity", 3),
                Map.entry("condition", "NEW"),
                Map.entry("dailyRate", "250.00"),
                Map.entry("deposit", "1000.00"),
                Map.entry("replacementCost", "8500.00"),
                Map.entry("specifications", Map.of("Voltage", "5V", "Interface", "UART"))
        ));

        String createdBody = mvc.perform(post("/api/v1/owner/equipment")
                        .header(AUTHORIZATION, tokenA)
                        .contentType(APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.brand").value(nullValue()))
                .andExpect(jsonPath("$.data.model").value("A1M8"))
                .andExpect(jsonPath("$.data.version").value(0))
                .andReturn().getResponse().getContentAsString();

        long id = json.readTree(createdBody).at("/data/id").asLong();

        // Update with current version succeeds and increments version
        String editPayload = listingJson("RPLIDAR A1M8 Pro", categoryId, "GOOD", "Robotics Lab 204", 2, "275.00", 0L);
        mvc.perform(put("/api/v1/owner/equipment/" + id)
                        .header(AUTHORIZATION, tokenA)
                        .contentType(APPLICATION_JSON)
                        .content(editPayload))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("RPLIDAR A1M8 Pro"))
                .andExpect(jsonPath("$.data.version").value(1));

        // Stale version fails with 409 Conflict
        mvc.perform(put("/api/v1/owner/equipment/" + id)
                        .header(AUTHORIZATION, tokenA)
                        .contentType(APPLICATION_JSON)
                        .content(editPayload))
                .andExpect(status().isConflict());

        // Upload valid PNG image and serve it back as JPEG
        MockMultipartFile pngFile = new MockMultipartFile(
                "file", "lidar.png", "image/png", tinyPngBytes()
        );
        mvc.perform(multipart("/api/v1/owner/equipment/" + id + "/image")
                        .file(pngFile)
                        .header(AUTHORIZATION, tokenA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.imageUrl").exists());

        mvc.perform(get("/api/v1/equipment/" + id + "/image"))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG));

        // Invalid upload is rejected
        MockMultipartFile badFile = new MockMultipartFile(
                "file", "fake.jpg", "image/jpeg", "not-an-image".getBytes(StandardCharsets.UTF_8)
        );
        mvc.perform(multipart("/api/v1/owner/equipment/" + id + "/image")
                        .file(badFile)
                        .header(AUTHORIZATION, tokenA))
                .andExpect(status().isBadRequest());

        // Deactivate listing -> hidden from public & other owners, still visible to owner A
        String latestOwnerList = mvc.perform(get("/api/v1/owner/equipment").header(AUTHORIZATION, tokenA))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long currentVersion = json.readTree(latestOwnerList).at("/data/0/version").asLong();

        mvc.perform(patch("/api/v1/owner/equipment/" + id + "/status")
                        .header(AUTHORIZATION, tokenA)
                        .contentType(APPLICATION_JSON)
                        .content("{\"status\":\"INACTIVE\",\"version\":" + currentVersion + "}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("INACTIVE"));

        mvc.perform(get("/api/v1/equipment/" + id)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/equipment/" + id).header(AUTHORIZATION, tokenB)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/equipment/" + id).header(AUTHORIZATION, tokenA)).andExpect(status().isOk());

        // Cross-owner isolation: Owner B cannot edit, toggle status, or upload image on Owner A's listing
        mvc.perform(put("/api/v1/owner/equipment/" + id)
                        .header(AUTHORIZATION, tokenB)
                        .contentType(APPLICATION_JSON)
                        .content(listingJson("Hijack", categoryId, "FAIR", "Elsewhere", 1, "10.00", currentVersion + 1)))
                .andExpect(status().isNotFound());

        mvc.perform(patch("/api/v1/owner/equipment/" + id + "/status")
                        .header(AUTHORIZATION, tokenB)
                        .contentType(APPLICATION_JSON)
                        .content("{\"status\":\"ACTIVE\",\"version\":" + (currentVersion + 1) + "}"))
                .andExpect(status().isNotFound());

        mvc.perform(multipart("/api/v1/owner/equipment/" + id + "/image")
                        .file(pngFile)
                        .header(AUTHORIZATION, tokenB))
                .andExpect(status().isNotFound());
    }

    @Test
    void marketplaceFilteringSortingAndWishlistWorkEndToEnd() throws Exception {
        long categoryId = anyCategoryId();
        User club = createUser(Role.CLUB_ADMIN, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);
        User student = createUser(Role.STUDENT, VerificationStatus.VERIFIED, AccountStatus.ACTIVE);

        String resp1 = mvc.perform(post("/api/v1/owner/equipment")
                        .header(AUTHORIZATION, bearer(club))
                        .contentType(APPLICATION_JSON)
                        .content(listingJson("Jetson Orin Nano", categoryId, "NEW", "Innovation Center", 1, "450.00", null)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long jetsonId = json.readTree(resp1).at("/data/id").asLong();

        mvc.perform(post("/api/v1/owner/equipment")
                        .header(AUTHORIZATION, bearer(club))
                        .contentType(APPLICATION_JSON)
                        .content(listingJson("ESP32 DevKit V1", categoryId, "GOOD", "Hostel Block C", 5, "40.00", null)))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/equipment")
                        .param("q", "Jetson")
                        .param("minPrice", "400")
                        .param("maxPrice", "500")
                        .param("condition", "NEW")
                        .param("location", "innovation")
                        .param("sort", "priceDesc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("Jetson Orin Nano"));

        mvc.perform(get("/api/v1/equipment")
                        .param("categoryId", String.valueOf(categoryId))
                        .param("sort", "priceAsc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements", greaterThanOrEqualTo(2)))
                .andExpect(jsonPath("$.data.items[0].name").value("ESP32 DevKit V1"));

        mvc.perform(get("/api/v1/equipment").param("sort", "invalid"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/equipment").param("minPrice", "500").param("maxPrice", "100"))
                .andExpect(status().isBadRequest());

        // Wishlist add, read, delete
        String studentToken = bearer(student);
        mvc.perform(put("/api/v1/wishlist/" + jetsonId).header(AUTHORIZATION, studentToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/wishlist").header(AUTHORIZATION, studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].id").value(jetsonId));
        mvc.perform(delete("/api/v1/wishlist/" + jetsonId).header(AUTHORIZATION, studentToken))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/wishlist").header(AUTHORIZATION, studentToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    private long anyCategoryId() {
        return categories.findAllByOrderByNameAsc().getFirst().getId();
    }

    private User createUser(Role role, VerificationStatus verif, AccountStatus status) {
        User u = new User();
        u.setFullName(role.name() + " User");
        u.setEmail(role.name().toLowerCase() + "-" + UUID.randomUUID() + "@protopool.test");
        u.setPasswordHash("hashed-password-not-used-with-jwt");
        u.setRole(role);
        u.setVerificationStatus(verif);
        u.setAccountStatus(status);
        u.setInstitutionName("NIT Robotics");
        return userRepository.save(u);
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateToken(user);
    }

    private String listingJson(
            String name,
            long categoryId,
            String condition,
            String location,
            int quantity,
            String dailyRate,
            Long version
    ) throws Exception {
        var payload = new java.util.LinkedHashMap<String, Object>();
        payload.put("name", name);
        payload.put("categoryId", categoryId);
        payload.put("description", "Tested robotics hardware listing ready for campus sharing.");
        payload.put("location", location);
        payload.put("quantity", quantity);
        payload.put("condition", condition);
        payload.put("dailyRate", dailyRate);
        if (version != null) {
            payload.put("version", version);
        }
        return json.writeValueAsString(payload);
    }

    private byte[] tinyPngBytes() throws Exception {
        BufferedImage img = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
