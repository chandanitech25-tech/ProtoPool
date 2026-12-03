package com.protopool.equipment;

import com.protopool.common.exception.*;
import com.protopool.user.model.*;
import com.protopool.user.service.UserService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.*;
import static com.protopool.equipment.EquipmentDtos.*;
import static com.protopool.equipment.EquipmentListing.*;

@Service
@Transactional(readOnly = true)
public class EquipmentService {
    private final Listings listings;
    private final Categories categories;
    private final Wishes wishes;
    private final UserService users;
    private final EntityManager em;
    private final ListingImages images;

    EquipmentService(Listings listings, Categories categories, Wishes wishes, UserService users,
                     EntityManager em, ListingImages images) {
        this.listings=listings;
        this.categories=categories;
        this.wishes=wishes;
        this.users=users;
        this.em=em;
        this.images=images;
    }

    public List<Category> categories() {
        return categories.findAllByOrderByNameAsc().stream().map(c -> new Category(c.id,c.name)).toList();
    }

    public Results browse(String q, Long category, BigDecimal min, BigDecimal max, Condition condition,
                          String location, String order, int page, int size) {
        if (page < 0 || size < 1 || size > 60 || (long)page * size > Integer.MAX_VALUE
                || (min != null && min.signum()<0) || (max != null && max.signum()<0)
                || (min != null && max != null && min.compareTo(max)>0)
                || (q != null && q.length()>160) || (location != null && location.length()>160)) {
            throw new BadRequestException("Invalid search range, text length or page.");
        }
        Sort sort = switch(order) {
            case "newest" -> Sort.by(Sort.Direction.DESC, "createdAt", "id");
            case "priceAsc" -> Sort.by("dailyRate","id");
            case "priceDesc" -> Sort.by(Sort.Direction.DESC,"dailyRate","id");
            default -> throw new BadRequestException("Unsupported sort order.");
        };
        Specification<EquipmentListing> spec = (root, query, cb) -> {
            var filters = new ArrayList<Predicate>();
            var owner = root.join("owner");
            filters.add(cb.equal(root.get("status"), Status.ACTIVE));
            filters.add(cb.equal(owner.get("accountStatus"), AccountStatus.ACTIVE));
            filters.add(cb.equal(owner.get("verificationStatus"), VerificationStatus.VERIFIED));
            filters.add(owner.get("role").in(Role.OWNER,Role.CLUB_ADMIN));
            if (category != null) filters.add(cb.equal(root.get("category").get("id"),category));
            if (condition != null) filters.add(cb.equal(root.get("condition"),condition));
            if (min != null) filters.add(cb.ge(root.get("dailyRate"),min));
            if (max != null) filters.add(cb.le(root.get("dailyRate"),max));
            if (location != null && !location.isBlank()) filters.add(cb.like(cb.lower(root.get("location")), pattern(location), '!'));
            if (q != null && !q.isBlank()) {
                String search = pattern(q);
                filters.add(cb.or(cb.like(cb.lower(root.get("name")),search,'!'),
                        cb.like(cb.lower(root.get("brand")),search,'!'),cb.like(cb.lower(root.get("model")),search,'!')));
            }
            return cb.and(filters.toArray(Predicate[]::new));
        };
        var result = listings.findAll(spec, PageRequest.of(page,size,sort));
        return new Results(result.map(e -> Result.from(e,false)).getContent(),page,result.getTotalPages(),result.getTotalElements());
    }

    private static String trimToNull(String value) {
        if (value == null) return null;
        String trimmed = value.strip();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String pattern(String term) {
        return "%" + term.strip().toLowerCase(Locale.ROOT).replace("!","!!").replace("%","!%").replace("_","!_") + "%";
    }

    private static boolean publicListing(EquipmentListing e) {
        return e.status == Status.ACTIVE && e.owner.requiresAdminVerification() && e.owner.isPrivilegedAccessUnlocked();
    }

    private EquipmentListing visible(long id, String email) {
        var e = listings.findById(id).orElseThrow(EquipmentService::missing);
        if (!publicListing(e) && !e.owner.getEmail().equalsIgnoreCase(email)) throw missing();
        return e;
    }

    private static ResourceNotFoundException missing() { return new ResourceNotFoundException("Listing not found."); }
    public Result details(long id, String email) { return Result.from(visible(id,email),true); }
    public byte[] image(long id, String email) { return images.read(visible(id,email).imageKey); }

    private User publisher(String email) {
        User user = users.requirePrivilegedVerifiedUser(email);
        if (!user.requiresAdminVerification()) throw new ForbiddenOperationException("An approved owner or club account is required.");
        return user;
    }

    public List<Result> mine(String email) {
        return listings.findByOwnerIdOrderByIdDesc(publisher(email).getId()).stream().map(e -> Result.from(e,true)).toList();
    }

    private EquipmentListing owned(long id, String email) {
        return listings.forOwnerUpdate(id,publisher(email).getId()).orElseThrow(EquipmentService::missing);
    }

    private void checkVersion(EquipmentListing e, Long version) {
        if (version == null) throw new BadRequestException("Include the current listing version.");
        if (e.version != version) throw new DuplicateResourceException("Listing changed. Reload before saving.");
    }

    @Transactional
    public Result create(String email, Input input) {
        var e = new EquipmentListing();
        e.owner=publisher(email);
        return save(e,input);
    }

    @Transactional
    public Result edit(long id, String email, Input input) {
        var e=owned(id,email);
        checkVersion(e,input.version());
        return save(e,input);
    }

    private Result save(EquipmentListing e, Input in) {
        e.category=categories.findById(in.categoryId()).orElseThrow(() -> new BadRequestException("Unknown category."));
        e.name=in.name().strip();
        e.brand=trimToNull(in.brand());
        e.model=trimToNull(in.model());
        e.description=in.description().strip();
        e.location=in.location().strip();
        e.quantity=in.quantity();
        e.dailyRate=in.dailyRate();
        e.deposit=in.deposit();
        e.replacementCost=in.replacementCost();
        e.condition=in.condition();
        e.specifications.clear();
        if (in.specifications()!=null) {
            var keys=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            in.specifications().forEach((key,value) -> {
                if (!keys.add(key.strip())) throw new BadRequestException("Specification names must be unique.");
                e.specifications.put(key.strip(),value.strip());
            });
        }
        return Result.from(listings.saveAndFlush(e),true);
    }

    @Transactional
    public Result status(long id, String email, StatusChange change) {
        var e=owned(id,email);
        checkVersion(e,change.version());
        e.status=change.status();
        return Result.from(listings.saveAndFlush(e),true);
    }

    @Transactional
    public Result upload(long id, String email, MultipartFile file) {
        var e=owned(id,email);
        String oldKey=e.imageKey;
        String newKey=images.store(file);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) images.discard(oldKey);
                else if (status == STATUS_ROLLED_BACK) images.discard(newKey);
            }
        });
        e.imageKey=newKey;
        return Result.from(listings.saveAndFlush(e),true);
    }

    public List<Result> wishlist(String email) {
        return wishes.saved(users.getUserByEmail(email).getId()).stream().filter(EquipmentService::publicListing)
                .map(e -> Result.from(e,false)).toList();
    }

    @Transactional
    public void wish(long id, String email, boolean add) {
        User user=users.getUserByEmail(email);
        em.lock(user, LockModeType.PESSIMISTIC_WRITE);
        if (!add) {
            wishes.deleteByUserIdAndEquipmentId(user.getId(),id);
            return;
        }
        var e=visible(id,null);
        if (!wishes.existsByUserIdAndEquipmentId(user.getId(),id)) {
            var w=new WishlistEntry();
            w.user=user;
            w.equipment=e;
            wishes.save(w);
        }
    }
}
