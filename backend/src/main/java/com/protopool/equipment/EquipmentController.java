package com.protopool.equipment;

import com.protopool.common.api.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;
import static com.protopool.equipment.EquipmentDtos.*;

@RestController
@RequestMapping("/api/v1")
public class EquipmentController {
    private final EquipmentService service;
    EquipmentController(EquipmentService service) { this.service=service; }

    @GetMapping("/categories")
    public ApiResponse<List<Category>> categories() { return ApiResponse.ok("Categories",service.categories()); }

    @GetMapping("/equipment")
    public ApiResponse<Results> browse(@RequestParam(required=false) String q,
            @RequestParam(required=false) Long categoryId, @RequestParam(required=false) BigDecimal minPrice,
            @RequestParam(required=false) BigDecimal maxPrice, @RequestParam(required=false) EquipmentListing.Condition condition,
            @RequestParam(required=false) String location, @RequestParam(defaultValue="newest") String sort,
            @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="12") int size) {
        return ApiResponse.ok("Equipment",service.browse(q,categoryId,minPrice,maxPrice,condition,location,sort,page,size));
    }

    @GetMapping("/equipment/{id}")
    public ApiResponse<Result> details(@PathVariable long id, Principal principal) {
        return ApiResponse.ok("Equipment details",service.details(id,principal==null ? null : principal.getName()));
    }

    @GetMapping("/equipment/{id}/image")
    public ResponseEntity<byte[]> image(@PathVariable long id, Principal principal) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(CacheControl.noStore())
                .body(service.image(id,principal==null ? null : principal.getName()));
    }

    @GetMapping("/owner/equipment")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<List<Result>> mine(Principal principal) {
        return ApiResponse.ok("My equipment",service.mine(principal.getName()));
    }

    @PostMapping("/owner/equipment") @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<Result> create(Principal principal, @Valid @RequestBody Input input) {
        return ApiResponse.ok("Listing created",service.create(principal.getName(),input));
    }

    @PutMapping("/owner/equipment/{id}")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<Result> edit(Principal principal,@PathVariable long id,@Valid @RequestBody Input input) {
        return ApiResponse.ok("Listing updated",service.edit(id,principal.getName(),input));
    }

    @PatchMapping("/owner/equipment/{id}/status")
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<Result> status(Principal principal,@PathVariable long id,@Valid @RequestBody StatusChange change) {
        return ApiResponse.ok("Listing status updated",service.status(id,principal.getName(),change));
    }

    @PostMapping(value="/owner/equipment/{id}/image", consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'CLUB_ADMIN')")
    public ApiResponse<Result> upload(Principal principal,@PathVariable long id,@RequestParam("file") MultipartFile file) {
        return ApiResponse.ok("Listing image updated",service.upload(id,principal.getName(),file));
    }

    @GetMapping("/wishlist")
    public ApiResponse<List<Result>> wishlist(Principal principal) {
        return ApiResponse.ok("Wishlist",service.wishlist(principal.getName()));
    }

    @PutMapping("/wishlist/{id}")
    public ApiResponse<Void> add(Principal principal,@PathVariable long id) {
        service.wish(id,principal.getName(),true);
        return ApiResponse.ok("Saved to wishlist",null);
    }

    @DeleteMapping("/wishlist/{id}")
    public ApiResponse<Void> remove(Principal principal,@PathVariable long id) {
        service.wish(id,principal.getName(),false);
        return ApiResponse.ok("Removed from wishlist",null);
    }
}
