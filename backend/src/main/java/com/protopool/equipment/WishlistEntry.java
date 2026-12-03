package com.protopool.equipment;

import com.protopool.user.model.User;
import jakarta.persistence.*;

@Entity
@Table(name = "equipment_wishlist", uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "equipment_id"}))
class WishlistEntry {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "user_id")
    User user;
    @ManyToOne(fetch = FetchType.LAZY, optional = false) @JoinColumn(name = "equipment_id")
    EquipmentListing equipment;
}
