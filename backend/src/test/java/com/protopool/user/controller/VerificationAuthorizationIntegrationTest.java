package com.protopool.user.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.protopool.auth.service.JwtService;
import com.protopool.user.model.Role;
import com.protopool.user.model.User;
import com.protopool.user.model.VerificationStatus;
import com.protopool.user.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class VerificationAuthorizationIntegrationTest {

    private static final String ME = "/api/v1/users/me";
    private static final String HISTORY = ME + "/verification-requests";
    private static final String QUEUE = "/api/v1/admin/verification-requests";
    private static final String APPLICATION = """
            {"organizationName":"Robotics Lab","justificationNotes":"I manage our lab equipment."}
            """;

    @Autowired private MockMvc mvc;
    @Autowired private UserRepository users;
    @Autowired private JwtService jwt;
    @Autowired private ObjectMapper json;
    @Value("${protopool.security.cookie.name:protopool_access_token}") private String authCookieName;

    @Test
    void anonymousReadsRequireSignIn() throws Exception {
        mvc.perform(get(ME)).andExpect(status().isUnauthorized());
        mvc.perform(get(HISTORY)).andExpect(status().isUnauthorized());
        mvc.perform(get(QUEUE)).andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"STUDENT", "OWNER", "CLUB_ADMIN"})
    void nonPlatformAdminsCannotListOrDecideRequests(Role role) throws Exception {
        User caller = account("caller", role);
        String bearer = bearer(caller);
        mvc.perform(get(QUEUE).header(AUTHORIZATION, bearer)).andExpect(status().isForbidden());
        mvc.perform(post(QUEUE + "/1/approve").header(AUTHORIZATION, bearer))
                .andExpect(status().isForbidden());
        mvc.perform(post(QUEUE + "/1/reject").header(AUTHORIZATION, bearer)
                        .contentType(APPLICATION_JSON).content("{\"remarks\":\"Missing proof\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void profileUpdatesAndHistoryAreScopedToSignedInUser() throws Exception {
        User owner = account("owner", Role.OWNER);
        submit(owner).andExpect(status().isCreated());
        User student = account("student", Role.STUDENT);
        String studentBearer = bearer(student);
        mvc.perform(put(ME).header(AUTHORIZATION, studentBearer)
                        .contentType(APPLICATION_JSON).content("{\"fullName\":\"Updated Student\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Updated Student"))
                .andExpect(jsonPath("$.data.email").value(student.getEmail()))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist());
        mvc.perform(get(ME).header(AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.fullName").value("owner"));
        mvc.perform(get(HISTORY).header(AUTHORIZATION, studentBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        submit(student).andExpect(status().isForbidden());
        mvc.perform(get(ME + "/privileged-access").header(AUTHORIZATION, studentBearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminApprovalUnlocksPendingOwnerAccess() throws Exception {
        User owner = account("owner", Role.OWNER);
        String ownerBearer = bearer(owner);
        mvc.perform(get(ME + "/privileged-access").header(AUTHORIZATION, ownerBearer))
                .andExpect(status().isForbidden());
        long id = submitAndGetId(owner);
        User admin = account("admin", Role.PLATFORM_ADMIN);
        String adminBearer = bearer(admin);
        mvc.perform(get(QUEUE).param("status", "PENDING").header(AUTHORIZATION, adminBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(id));
        mvc.perform(post(QUEUE + "/{id}/approve", id).header(AUTHORIZATION, adminBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("VERIFIED"))
                .andExpect(jsonPath("$.data.reviewedByUserId").value(admin.getId()));
        mvc.perform(get(QUEUE).param("status", "PENDING").header(AUTHORIZATION, adminBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(ME + "/privileged-access").header(AUTHORIZATION, ownerBearer))
                .andExpect(status().isOk());
    }

    @Test
    void rejectedClubAdminSeesReasonAndRemainsRestricted() throws Exception {
        User club = account("club", Role.CLUB_ADMIN);
        long id = submitAndGetId(club);
        String adminBearer = bearer(account("admin", Role.PLATFORM_ADMIN));
        mvc.perform(post(QUEUE + "/{id}/reject", id).header(AUTHORIZATION, adminBearer)
                        .contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(QUEUE + "/{id}/reject", id).header(AUTHORIZATION, adminBearer)
                        .contentType(APPLICATION_JSON).content("{\"remarks\":\"Provide club affiliation\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
        String clubBearer = bearer(club);
        mvc.perform(get(HISTORY).header(AUTHORIZATION, clubBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].adminRemarks").value("Provide club affiliation"));
        mvc.perform(get(ME + "/dashboard").header(AUTHORIZATION, clubBearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.privilegedFeaturesEnabled").value(false));
        mvc.perform(get(ME + "/privileged-access").header(AUTHORIZATION, clubBearer))
                .andExpect(status().isForbidden());
    }

    @Test
    void cookieProfileUpdateRequiresCsrfToken() throws Exception {
        User owner = account("owner", Role.OWNER);
        Cookie login = new Cookie(authCookieName, jwt.generateToken(owner));
        mvc.perform(get(ME).cookie(login)).andExpect(status().isOk());
        mvc.perform(put(ME).cookie(login).contentType(APPLICATION_JSON).content("{\"fullName\":\"Updated Owner\"}"))
                .andExpect(status().isForbidden());
    }

    private User account(String name, Role role) {
        User user = new User();
        user.setFullName(name);
        user.setEmail(name + "@example.test");
        user.setPasswordHash("unused-in-jwt-test");
        user.setRole(role);
        user.setVerificationStatus(user.requiresAdminVerification() ? VerificationStatus.PENDING : VerificationStatus.VERIFIED);
        return users.save(user);
    }

    private String bearer(User user) {
        return "Bearer " + jwt.generateToken(user);
    }

    private ResultActions submit(User applicant) throws Exception {
        return mvc.perform(post(HISTORY).header(AUTHORIZATION, bearer(applicant))
                .contentType(APPLICATION_JSON).content(APPLICATION));
    }

    private long submitAndGetId(User applicant) throws Exception {
        String response = submit(applicant).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).required("data").required("id").longValue();
    }
}
