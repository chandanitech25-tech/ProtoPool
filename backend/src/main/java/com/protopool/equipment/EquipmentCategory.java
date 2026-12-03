package com.protopool.equipment;

import jakarta.persistence.*;

@Entity
@Table(name = "equipment_categories")
public class EquipmentCategory {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @Column(nullable = false, unique = true, length = 100)
    String name;

    public Long getId() { return id; }
    public String getName() { return name; }
}
