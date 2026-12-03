package com.protopool.equipment;

import com.protopool.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "protopool.seed.demo-equipment=true")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@Transactional
class DemoEquipmentSeederTest {

    @Autowired private DemoEquipmentSeeder seeder;
    @Autowired private UserRepository users;
    @Autowired private Listings listings;
    @Autowired private MockMvc mvc;

    @Test
    void demoSeederCreatesNineIdempotentSampleListingsWithoutTouchingRealUsers() throws Exception {
        var demoClub = users.findByEmailIgnoreCase(DemoEquipmentSeeder.DEMO_CLUB_EMAIL).orElseThrow();
        var seeded = listings.findByOwnerIdOrderByIdDesc(demoClub.getId());
        assertThat(seeded).hasSize(9);
        assertThat(seeded).allMatch(item -> item.sample);

        // Running the seeder a second time must be idempotent
        seeder.run(new DefaultApplicationArguments());
        assertThat(listings.findByOwnerIdOrderByIdDesc(demoClub.getId())).hasSize(9);

        mvc.perform(get("/api/v1/equipment").param("size", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(9))
                .andExpect(jsonPath("$.data.items[*].sample").value(everyItem(org.hamcrest.Matchers.is(true))))
                .andExpect(jsonPath("$.data.items[*].imageUrl").value(everyItem(startsWith("/assets/samples/"))));
    }
}
