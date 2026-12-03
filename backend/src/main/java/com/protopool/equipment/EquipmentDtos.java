package com.protopool.equipment;

import jakarta.validation.constraints.*;
import com.protopool.user.model.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static com.protopool.equipment.EquipmentListing.*;

public final class EquipmentDtos {
    private EquipmentDtos() {}
    public record Input(@NotBlank @Size(max=160) String name, @NotNull @Positive Long categoryId,
                        @Size(max=100) String brand, @Size(max=100) String model,
                        @NotBlank @Size(max=3000) String description, @NotBlank @Size(max=160) String location,
                        @NotNull @Positive Integer quantity, @NotNull Condition condition,
                        @NotNull @PositiveOrZero @Digits(integer=10,fraction=2) BigDecimal dailyRate,
                        @PositiveOrZero @Digits(integer=10,fraction=2) BigDecimal deposit,
                        @PositiveOrZero @Digits(integer=10,fraction=2) BigDecimal replacementCost,
                        @Size(max=32) Map<@NotBlank @Size(max=80) String,@NotBlank @Size(max=240) String> specifications,
                        @PositiveOrZero Long version) {}
    public record StatusChange(@NotNull Status status, @NotNull @PositiveOrZero Long version) {}
    public record Category(Long id, String name) {}
    public record Result(Long id, String name, Long categoryId, String categoryName, String brand, String model,
                         String description, Map<String,String> specifications, Long ownerId, String ownerName,
                         boolean verifiedOwner, String location, int quantity, Condition condition,
                         BigDecimal dailyRate, BigDecimal deposit, BigDecimal replacementCost, String imageUrl,
                         Status status, boolean sample, long version, Instant createdAt, Instant updatedAt) {
        static Result from(EquipmentListing e, boolean includeSpecs) {
            return from(e, includeSpecs, e.quantity);
        }

        static Result from(EquipmentListing e, boolean includeSpecs, int availableQuantity) {
            User owner = e.owner;
            String image = e.imageKey == null ? null : "/api/v1/equipment/" + e.id + "/image?v=" + e.version;
            if (e.sample && e.imageKey != null && e.imageKey.startsWith("sample-")) image = "/assets/samples/" + e.imageKey.substring(7) + ".webp";
            return new Result(e.id,e.name,e.category.getId(),e.category.getName(),e.brand,e.model,
                    e.description,includeSpecs ? Map.copyOf(e.specifications) : Map.of(),owner.getId(),owner.getFullName(),
                    owner.getVerificationStatus()==VerificationStatus.VERIFIED && owner.getAccountStatus()==AccountStatus.ACTIVE,
                    e.location,availableQuantity,e.condition,e.dailyRate,e.deposit,e.replacementCost,image,e.status,
                    e.sample,e.version,e.createdAt,e.updatedAt);
        }
    }
    public record Results(List<Result> items, int page, int totalPages, long totalElements) {}
}
