package com.protopool.equipment;

import com.protopool.inventory.model.MovementType;
import com.protopool.inventory.repository.EquipmentInventoryRepository;
import com.protopool.inventory.repository.InventoryMovementRepository;
import com.protopool.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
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
    @Autowired private EquipmentInventoryRepository inventoryRepository;
    @Autowired private InventoryMovementRepository movementRepository;
    @Autowired private MockMvc mvc;

    @Test
    void demoSeederCreatesNineIdempotentSampleListingsWithoutTouchingRealUsers() throws Exception {
        var demoClub = users.findByEmailIgnoreCase(DemoEquipmentSeeder.DEMO_CLUB_EMAIL).orElseThrow();
        var seeded = listings.findByOwnerIdOrderByIdDesc(demoClub.getId());
        assertThat(seeded).hasSize(21);
        assertThat(seeded).allMatch(item -> item.sample);
        assertThat(inventoryRepository.findAllByOwnerId(demoClub.getId())).hasSize(21);
        assertThat(movementRepository.findByEquipmentOwnerIdOrderByCreatedAtDescIdDesc(
                demoClub.getId(), PageRequest.of(0, 30)).getContent())
                .hasSize(21)
                .allMatch(m -> m.getMovementType() == MovementType.INITIALIZE);

        // Running the seeder a second time must be idempotent
        seeder.run(new DefaultApplicationArguments());
        assertThat(listings.findByOwnerIdOrderByIdDesc(demoClub.getId())).hasSize(21);
        assertThat(inventoryRepository.findAllByOwnerId(demoClub.getId())).hasSize(21);

        var mvcRes = mvc.perform(get("/api/v1/equipment").param("size", "30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(21))
                .andExpect(jsonPath("$.data.items[*].sample").value(everyItem(org.hamcrest.Matchers.is(true))))
                .andExpect(jsonPath("$.data.items[*].imageUrl").value(everyItem(startsWith("/assets/samples/"))))
                .andReturn();
        String body = mvcRes.getResponse().getContentAsString();
        for (String expected : java.util.List.of(
                "Arduino UNO", "Arduino Mega", "Raspberry Pi 4", "ESP32", "ESP8266",
                "Ultrasonic Sensor", "IR Sensor", "Temperature and Humidity Sensor",
                "Servo Motor", "DC Motor", "L298N Motor Driver", "Stepper Motor",
                "Breadboard", "Jumper Wire Kit", "Digital Multimeter", "Oscilloscope",
                "3D Printer", "Robotics Starter Kit", "Battery and Power Supply", "Soldering Station"
        )) {
            assertThat(body).contains(expected);
        }
    }
}
