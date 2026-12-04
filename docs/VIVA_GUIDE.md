# ProtoPool — Academic & Viva Guide (Hinglish + English)

Yeh guide ProtoPool ke Phases 1–4 (Foundation, Authentication/MySQL, Robotics Marketplace, aur Inventory/Concurrency/Maintenance) mein use hue saare core CS aur software engineering concepts ko explain karti hai. Phase 4 deep dives ke liye dekhein: [CONCURRENCY_AND_DSA.md](CONCURRENCY_AND_DSA.md), [MAINTENANCE.md](MAINTENANCE.md), aur [INVENTORY_UI_AND_ACADEMIC_GUIDE.md](INVENTORY_UI_AND_ACADEMIC_GUIDE.md).

---

## 1. Architecture & Core Technologies (Hinglish Summary)

- **Java OOP (Encapsulation, Inheritance, Abstraction, Polymorphism):**
  - Har domain (`User`, `VerificationRequest`, `EquipmentListing`, `EquipmentCategory`, `WishlistEntry`) apne state aur domain helpers (jaise `user.requiresAdminVerification()`, `user.isPrivilegedAccessUnlocked()`) encapsulate karta hai.
  - `ListingImages` interface abstraction deta hai taaki future mein `LocalListingImages` ko S3/cloud storage implementation se bina service badle replace kiya ja sake.
  - Java 25 `record` DTOs (`ApiResponse<T>`, `UserProfileResponse`, `EquipmentDtos.Result`) immutable API contracts enforce karte hain aur kabhi `passwordHash` expose nahi karte.
- **Spring Boot & Spring MVC:**
  - Modular monolith architecture mein `@RestController` (`AuthController`, `UserController`, `AdminVerificationController`, `EquipmentController`, `HealthController`) HTTP requests validate karke `@Service` layer ko delegate karte hain.
- **Hibernate ORM & Spring Data JPA:**
  - JPA entities (`@Entity`, `@Table`, `@ManyToOne(fetch = LAZY)`, `@ElementCollection`, `@Version`) Java objects ko MySQL tables se map karte hain.
  - `JpaSpecificationExecutor` dynamic multi-filter search (`q`, `categoryId`, `minPrice`, `maxPrice`, `condition`, `location`) SQL injection ke bina build karta hai.
  - `@EntityGraph` N+1 query problem avoid karta hai aur `@Version` concurrent edit conflicts (`409 Conflict`) rokta hai.
- **DBMS & Normalization (3NF):**
  - `users` aur `verification_requests` alag hain taaki rejection + resubmission history bina data duplication ke track ho sake.
  - `equipment_categories` normalized lookup table hai (12 categories); `equipment_specifications` key-value attributes store karta hai (`PRIMARY KEY (equipment_id, spec_key)`); `equipment_wishlist` many-to-many junction table hai unique `(user_id, equipment_id)` constraint ke saath.
- **Spring Security, JWT HttpOnly Cookies & CSRF:**
  - Passwords `BCryptPasswordEncoder` se hash hote hain.
  - Login/Registration par `JwtService` HS256 JWT banakar `HttpOnly`, `SameSite=Lax` cookie mein bhejta hai taaki JavaScript (`localStorage`) token chura na sake (XSS protection).
  - Cookie-based mutations par `CookieCsrfTokenRepository` + `SpaCsrfTokenRequestHandler` (`X-XSRF-TOKEN`) CSRF attacks rokta hai.
  - `LoginAttemptService` brute-force login attempts throttle karta hai (`429 Too Many Requests`).
- **Advanced Vanilla JavaScript:**
  - ES Modules (`import`/`export`), `async/await` + `fetch()` with `AbortController` timeouts, `URLSearchParams` + `history.pushState` filtering, safe DOM creation (`textContent` instead of `innerHTML` to prevent XSS), aur `FormData` multipart image upload.
- **Exception Handling & Testing:**
  - `@RestControllerAdvice` (`GlobalExceptionHandler`) sabhi exceptions ko uniform `ApiResponse.error(...)` HTTP codes (`400`, `401`, `403`, `404`, `409`, `413`, `429`) mein convert karta hai.
  - JUnit 5, Mockito, Spring MockMvc, Playwright/Chrome E2E tests, MySQL restart-persistence test, aur Python `unittest` poori stack verify karte hain.

---

## 2. Important Viva Questions & Answers

**Q1. Why did ProtoPool choose a Modular Monolith over Microservices?**  
**A:** Early-stage startup validation mein single deployable Spring Boot JAR fast iteration, ACID transactions (jaise verification approval ya inventory updates), aur zero network/deployment overhead deta hai, jabki clean package boundaries (`auth`, `user`, `equipment`) future extraction ko aasaan rakhti hain.

**Q2. Why store the JWT in an `HttpOnly` cookie instead of `localStorage`?**  
**A:** `localStorage` ko koi bhi injected script (XSS) padh sakti hai. `HttpOnly` cookie ko browser JavaScript read nahi kar sakta. Cookie attacks (CSRF) rokne ke liye saath mein `SameSite=Lax` aur `X-XSRF-TOKEN` double-submit CSRF protection lagayi gayi hai.

**Q3. How do you prevent a student or unverified owner from publishing equipment?**  
**A:** Teen layers par: (1) `SecurityConfig` `/api/v1/owner/**` ko sirf `ROLE_OWNER` aur `ROLE_CLUB_ADMIN` tak restrict karta hai (`403` for `STUDENT`/`PLATFORM_ADMIN`), (2) `@PreAuthorize` method-level check lagata hai, aur (3) `EquipmentService.publisher(...)` database se verify karta hai ki user `ACTIVE` aur `VERIFIED` dono ho.

**Q4. How is cross-owner modification prevented, and how do concurrent edits behave?**  
**A:** `Listings.forOwnerUpdate(id, ownerId)` row ko `PESSIMISTIC_WRITE` lock ke saath sirf `owner.id` match hone par load karta hai (doosre owner ko `404` milta hai). Saath hi `@Version` optimistic locking check karti hai ki client purane version ko overwrite na kare (`409 Conflict`).

**Q5. How do you prevent SQL injection in dynamic marketplace search?**  
**A:** `EquipmentService.browse()` JPA Criteria API (`Specification<EquipmentListing>`) aur parameterized `Predicate`s use karta hai, aur `LIKE` wildcards (`!`, `%`, `_`) ko escape karta hai. Koi raw string-concatenated SQL query use nahi hoti.

**Q6. Why are image uploads re-encoded on the server?**  
**A:** Sirf file extension trust karne ke bajaye `LocalListingImages` `ImageIO` se actual JPEG/PNG image decode karta hai, dimensions/size limit (≤ 4 MiB, ≤ 12 MP) check karta hai, aur ek naye `BufferedImage` mein redraw karke fresh UUID `.jpg` save karta hai—taaki EXIF metadata ya embedded malicious payloads strip ho jaayein.

**Q7. How does `MysqlPersistenceIT` prove real database persistence?**  
**A:** Yeh `mysql` profile aur `--spring.jpa.hibernate.ddl-auto=validate` ke saath actual packaged JAR ko start karta hai, real MySQL `protopool` DB mein accounts, verification approval, equipment listing aur wishlist save karta hai, JVM stop karke dobara start karta hai, aur naye process se wahi records wapas verify karta hai.

**Q8. How did Phase 4 prevent race conditions, deadlocks, and CSV injection?**  
**A:** Inventory aur maintenance mutations canonical parent-to-child row locking (`EquipmentListing -> EquipmentInventory -> EquipmentAsset -> MaintenanceRecord`) ke saath `@Transactional` aur `@Version` use karti hain (`409 Conflict` on stale edits), generic `/adjust` active maintenance units ko bypass nahi kar sakta, aur `CsvExportService` streaming UTF-8 output mein `=`, `+`, `-`, `@`, tab/CR triggers ko `'` se neutralize karta hai.

**Q9. How does Phase 5 compute availability and prevent double-booking or waitlist races?**  
**A:** [BOOKING_ARCHITECTURE.md](BOOKING_ARCHITECTURE.md) aur [WAITLIST_AND_DSA.md](WAITLIST_AND_DSA.md) mein documented hai: `BookingAvailabilityService` healthy stock (`available + reserved + issued`) mein se `O(n log n)` sweep-line peak (`CONFIRMED` + `ISSUED`) subtract karta hai; booking & waitlist mutations `Isolation.READ_COMMITTED` + canonical `PESSIMISTIC_WRITE` (`EquipmentListing -> EquipmentInventory -> Booking -> WaitlistEntry`) use karti hain; aur waitlist promotions `@TransactionalEventListener(phase = AFTER_COMMIT)` + `REQUIRES_NEW` locks se run hoti hain.

**Q10. How does the student booking frontend avoid race conditions and XSS while staying Vanilla JS?**  
**A:** [STUDENT_BOOKING_UI.md](STUDENT_BOOKING_UI.md) mein documented hai: `booking-panel.js` fast date/quantity edits par `220ms` debouncing + `AbortController` + sequence counter use karta hai taaki purani slow responses naye quotation/availability UI ko overwrite na karein; authentication `HttpOnly` cookie + `X-XSRF-TOKEN` CSRF par rehta hai (kabhi `localStorage` nahi), aur sabhi dynamic DOM elements `document.createElement` + `.textContent` se bante hain (zero `innerHTML`).

**Q11. How do Owner Reservation Calendar and Conflict Management stay accurate across paginated booking lists (`Phase 5F`)?**  
**A:** [OWNER_BOOKING_UI.md](OWNER_BOOKING_UI.md) mein documented hai: calendar ke liye dedicated read-only endpoint `GET /api/v1/owner/bookings/calendar` (`[from, to)` max 62 days, `startDate < to && endDate > from`) use hota hai taaki cross-month aur multi-page confirmed reservations kabhi miss na hon, aur `PENDING` requests confirmed capacity ko lock nahi karte. Concurrent approvals par UI kabhi auto-retry nahi karta—HTTP `409 Conflict` milte hi `#conflict-banner` dikhakar fresh state reload karwata hai.

**Q12. How does Phase 5G secure QR-based pickup/return handovers against replay, spoofing, and inventory mismatch?**  
**A:** [QR_AND_CUSTODY_ARCHITECTURE.md](QR_AND_CUSTODY_ARCHITECTURE.md) mein documented hai: `QrCodeService` local ZXing library se QR PNG generate karta hai aur database me raw token ki jagah sirf `SHA-256` hash (`booking_handover_tokens`) save karta hai. Scan/verify read-only preview deta hai aur sirf booking ke verified `OWNER`/`CLUB_ADMIN` dwara explicit confirm karne par `EquipmentListing -> EquipmentInventory -> EquipmentAsset (sorted) -> MaintenanceRecord -> Booking -> BookingHandoverToken` lock order mein token `CONSUMED`, asset `ISSUED`, aur physical stock update ek single `READ_COMMITTED` ACID transaction mein commit hote hain. Return par mandatory inspection damaged units ko automatically `OPEN` maintenance ticket mein convert karti hai.

**Q13. Why does the Budget Optimizer run BOTH 0-1 Multiple-Choice Knapsack DP and Greedy heuristics side by side, and what are its COA rules?**  
**A:** Greedy (`priority / cost` sorting, `O(N log N)`) fast heuristic hai, lekin classic Knapsack counterexamples mein budget cap ke paas sub-optimal choice select kar sakta hai. Multiple-Choice 0-1 Knapsack DP (`O(M * B_u * K)`, quantized rupee units) guaranteed optimal utility dhoondhta hai aur saath hi quantization rounding + limitations transparently report karta hai. Hardware Compatibility Checker 3.3V vs 5V logic level mismatch, Raspberry Pi par native `ANALOG` ADC missing error, GPIO pin budget exhaustion, supply current budget overload, aur motor-vs-driver voltage/current ratings check karta hai — aur missing COA specs hone par guess karne ke bajaye `INSUFFICIENT_INFO` return karta hai.

**Q14. How does Python Analytics (`analytics/protopool_analytics.py`) guarantee honest startup metrics and demand forecasting?**  
**A:** Pandas (`DataFrame`) aur NumPy (`polyfit` linear trend + 3-week moving average) owner data process karte hain with strict safeguards: (1) Zero working-capacity par `utilizationPct = null` (no `ZeroDivisionError`), (2) Student savings sirf tab calculate hoti hain jab DB `equipment_coa_specs.reference_purchase_price_inr` recorded ho, (3) Revenue clearly **"Estimated Rental Value"** label hota hai aur refundable deposits alag track hote hain (no fake payment gateway settlement), aur (4) `< 4` weekly time buckets ya `< 3` bookings par forecast `INSUFFICIENT_DATA` emit karta hai.



