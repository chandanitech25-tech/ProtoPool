package com.protopool.engineering.service;

import com.protopool.engineering.dto.EngineeringDtos.CoaSpecView;
import com.protopool.equipment.EquipmentListing;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic slot-eligibility and technical-requirement matcher shared by
 * {@link ProjectBuilderService} and {@link BudgetOptimizerService} so both algorithms
 * operate strictly over valid category, component-type, and keyword-matched equipment.
 */
final class SlotMatchingSupport {

    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9]+");
    private static final Pattern HYPHENATED_TOKEN = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)+");

    private static final Set<String> NOISE_WORDS = Set.of(
            "main", "primary", "secondary", "optional", "required", "slot", "component",
            "equipment", "device", "unit", "pack", "set", "kit", "module", "board",
            "system", "lab", "test", "for", "and", "the", "with", "into", "from"
    );

    private static final Set<String> CONTROLLER_KEYWORDS = Set.of(
            "arduino", "uno", "mega", "esp32", "esp8266", "nodemcu", "stm32",
            "raspberry", "sbc", "jetson", "mcu", "microcontroller", "controller"
    );

    private static final Set<String> PASSIVE_PROTOTYPING_TOKENS = Set.of(
            "jumper", "dupont", "wire", "wires", "cable", "breadboard", "solderless", "3d", "printer"
    );

    private SlotMatchingSupport() {
    }

    enum ListingRole {
        CONTROLLER,
        SENSOR,
        MOTOR_DRIVER,
        ACTUATOR,
        POWER_SUPPLY,
        INSTRUMENT,
        PROTOTYPING,
        COMM_MODULE,
        OTHER
    }

    enum SlotRole {
        CONTROLLER,
        SENSOR,
        MOTOR_DRIVER,
        ACTUATOR,
        POWER_SUPPLY,
        INSTRUMENT,
        ANY
    }

    record MatchEvaluation(boolean eligible, int score, String reason) {
        static MatchEvaluation ineligible() {
            return new MatchEvaluation(false, 0, "");
        }
    }

    static MatchEvaluation evaluate(
            String slotName,
            String preferredCategory,
            List<String> rawKeywords,
            EquipmentListing listing,
            CoaSpecView coa
    ) {
        String catName = normalize(listing.getCategory() != null ? listing.getCategory().getName() : "");
        String catNeedle = normalize(preferredCategory);

        StringBuilder identityRaw = new StringBuilder();
        append(identityRaw, listing.getName());
        append(identityRaw, listing.getBrand());
        append(identityRaw, listing.getModel());
        if (listing.getSpecifications() != null) {
            listing.getSpecifications().forEach((k, v) -> {
                append(identityRaw, k);
                append(identityRaw, v);
            });
        }
        String identityLower = identityRaw.toString().toLowerCase(Locale.ROOT);
        String descLower = listing.getDescription() != null ? listing.getDescription().toLowerCase(Locale.ROOT) : "";

        Set<String> identityTokens = tokenize(identityLower);
        Set<String> catTokens = tokenize(catName);
        Set<String> descTokens = tokenize(descLower);

        ListingRole listingRole = classifyListingRole(catName, identityTokens, coa);
        List<String> keywords = cleanKeywords(rawKeywords);
        SlotRole slotRole = classifySlotRole(slotName, catNeedle, keywords);

        // 1. Strict Category Guard (with explicit engineering domain bridges only)
        int score = 0;
        StringBuilder reason = new StringBuilder();
        if (!catNeedle.isBlank()) {
            if (!isCategoryCompatible(catNeedle, catName, listingRole, keywords, identityTokens)) {
                return MatchEvaluation.ineligible();
            }
            if (catName.equals(catNeedle) || catName.contains(catNeedle) || catNeedle.contains(catName)) {
                score += 45;
                reason.append("Category match");
            } else {
                score += 35;
                reason.append("Compatible MCU/IoT category match");
            }
        }

        // 2. Strict Component-Type Compatibility Guard (blocks passive wires/tools from controller/sensor/PSU slots even when category is omitted)
        if (!isRoleCompatible(slotRole, listingRole, identityTokens, catName, keywords)) {
            return MatchEvaluation.ineligible();
        }

        // 3. Technical Keyword & Spec Match (whole-token / bounded-phrase matching so 'controller' never matches 'microcontroller')
        if (!keywords.isEmpty()) {
            int kwHits = 0;
            for (String kw : keywords) {
                if (matchesPhraseOrToken(kw, identityLower, identityTokens, catTokens)) {
                    score += 30;
                    kwHits++;
                } else if (matchesPhraseOrToken(kw, descLower, descTokens, Set.of())) {
                    score += 12;
                    kwHits++;
                }
            }
            if (kwHits == 0) {
                return MatchEvaluation.ineligible();
            }
            if (!reason.isEmpty()) reason.append(" + ");
            reason.append("Technical keyword match");
        } else {
            // No explicit keyword entered: inspect meaningful tokens from slotName without letting noise words match
            List<String> slotTokens = cleanKeywords(List.of(slotName != null ? slotName : ""));
            for (String token : slotTokens) {
                if (matchesPhraseOrToken(token, identityLower, identityTokens, catTokens)) {
                    score += 15;
                }
            }
            if (catNeedle.isBlank() && score == 0) {
                return MatchEvaluation.ineligible();
            }
            if (reason.isEmpty()) {
                reason.append("Category/component match");
            }
        }

        if (score < 20 && catNeedle.isBlank()) {
            return MatchEvaluation.ineligible();
        }
        return new MatchEvaluation(true, score, reason.toString());
    }

    static List<String> cleanKeywords(List<String> rawKeywords) {
        if (rawKeywords == null || rawKeywords.isEmpty()) return List.of();
        Set<String> cleaned = new LinkedHashSet<>();
        for (String entry : rawKeywords) {
            if (entry == null || entry.isBlank()) continue;
            String lower = entry.trim().toLowerCase(Locale.ROOT);
            // Keep explicit short multi-word technical terms like "motor driver" or "power supply"
            String[] words = TOKEN_SPLIT.split(lower);
            List<String> kept = new java.util.ArrayList<>();
            for (String w : words) {
                if (w.length() >= 2 && !NOISE_WORDS.contains(w)) {
                    kept.add(w);
                }
            }
            if (kept.size() > 1 && words.length <= 3) {
                // Keep both the full phrase (when multi-word query phrase) and individual technical tokens
                cleaned.add(String.join(" ", kept));
            }
            cleaned.addAll(kept);
        }
        return List.copyOf(cleaned);
    }

    private static ListingRole classifyListingRole(String catName, Set<String> identityTokens, CoaSpecView coa) {
        String family = coa != null && coa.controllerFamily() != null
                ? coa.controllerFamily().toUpperCase(Locale.ROOT)
                : "";
        String motorType = coa != null && coa.motorType() != null
                ? coa.motorType().toUpperCase(Locale.ROOT)
                : "";

        if (family.contains("DRIVER") || (coa != null && coa.driverMaxCurrentA() != null)
                || containsAny(identityTokens, "l298", "l298n", "a4988", "h-bridge", "driver")) {
            return ListingRole.MOTOR_DRIVER;
        }
        if (containsAny(identityTokens, PASSIVE_PROTOTYPING_TOKENS)
                || catName.contains("prototyping") || catName.contains("3d printer")) {
            if (identityTokens.contains("soldering") && catName.contains("laboratory")) {
                return ListingRole.INSTRUMENT;
            }
            return ListingRole.PROTOTYPING;
        }
        if (catName.contains("microcontroller") || catName.contains("single board")
                || family.contains("ARDUINO") || family.contains("ESP") || family.contains("RASPBERRY") || family.contains("STM")
                || (catName.contains("iot") && containsAny(identityTokens, "esp32", "esp8266", "nodemcu", "arduino", "stm32"))) {
            return ListingRole.CONTROLLER;
        }
        if (catName.contains("sensor") || "PERIPHERAL".equals(family) && containsAny(identityTokens, "sensor", "ultrasonic", "hc-sr04", "dht22", "lidar", "ir")) {
            return ListingRole.SENSOR;
        }
        if (catName.contains("power") || family.contains("POWER")) {
            return ListingRole.POWER_SUPPLY;
        }
        if (catName.contains("laboratory") || "INSTRUMENT".equals(family)) {
            return ListingRole.INSTRUMENT;
        }
        if (catName.contains("motor") || catName.contains("robotics kit") || (!motorType.isEmpty() && !"NONE".equals(motorType))) {
            return ListingRole.ACTUATOR;
        }
        if (catName.contains("communication")) {
            return ListingRole.COMM_MODULE;
        }
        return ListingRole.OTHER;
    }

    private static SlotRole classifySlotRole(String slotName, String catNeedle, List<String> keywords) {
        String combined = (normalize(slotName) + " " + catNeedle + " " + String.join(" ", keywords)).trim();
        Set<String> tokens = tokenize(combined);

        if (catNeedle.contains("power") || combined.contains("power supply") || containsAny(tokens, "battery", "lipo", "psu")) {
            return SlotRole.POWER_SUPPLY;
        }
        if (combined.contains("motor driver") || containsAny(tokens, "driver", "h-bridge", "l298", "l298n", "a4988")) {
            return SlotRole.MOTOR_DRIVER;
        }
        if (catNeedle.contains("microcontroller") || catNeedle.contains("single board")
                || (containsAny(tokens, CONTROLLER_KEYWORDS) && !containsAny(tokens, PASSIVE_PROTOTYPING_TOKENS))) {
            return SlotRole.CONTROLLER;
        }
        if (catNeedle.contains("sensor") || containsAny(tokens, "sensor", "ultrasonic", "hc-sr04", "dht", "dht22", "bme", "lidar", "tof", "imu")) {
            return SlotRole.SENSOR;
        }
        if (catNeedle.contains("laboratory") || containsAny(tokens, "oscilloscope", "multimeter", "soldering")) {
            return SlotRole.INSTRUMENT;
        }
        if (catNeedle.contains("motor") || catNeedle.contains("robotics kit")
                || containsAny(tokens, "servo", "stepper", "motor", "chassis", "rover")) {
            return SlotRole.ACTUATOR;
        }
        return SlotRole.ANY;
    }

    private static boolean isCategoryCompatible(
            String catNeedle,
            String catName,
            ListingRole listingRole,
            List<String> keywords,
            Set<String> identityTokens
    ) {
        if (catName.equals(catNeedle) || catName.contains(catNeedle) || catNeedle.contains(catName)) {
            return true;
        }
        // Bridge 1: Microcontrollers slot may include true programmable IoT MCU boards (ESP32/ESP8266), never passive radios/wires
        if (catNeedle.contains("microcontroller") && catName.contains("iot") && listingRole == ListingRole.CONTROLLER) {
            return true;
        }
        // Bridge 2: Robotics Kits actuator slot (e.g., Robotic Arm / Actuators with servo/stepper keywords) may include Motors & Motor Drivers
        if (catNeedle.contains("robotics kit") && catName.contains("motor")
                && keywords.stream().anyMatch(k -> k.contains("servo") || k.contains("stepper") || k.contains("motor") || k.contains("arm"))) {
            return true;
        }
        // Bridge 3: Laboratory Equipment slot explicitly asking for soldering tools may include Soldering Station
        if (catNeedle.contains("laboratory") && catName.contains("prototyping")
                && keywords.stream().anyMatch(k -> k.contains("soldering"))
                && identityTokens.contains("soldering")) {
            return true;
        }
        return false;
    }

    private static boolean isRoleCompatible(
            SlotRole slotRole,
            ListingRole listingRole,
            Set<String> identityTokens,
            String catName,
            List<String> keywords
    ) {
        return switch (slotRole) {
            case CONTROLLER -> listingRole == ListingRole.CONTROLLER;
            case MOTOR_DRIVER -> listingRole == ListingRole.MOTOR_DRIVER;
            case POWER_SUPPLY -> listingRole == ListingRole.POWER_SUPPLY;
            case SENSOR -> listingRole == ListingRole.SENSOR;
            case INSTRUMENT -> listingRole == ListingRole.INSTRUMENT
                    || (keywords.stream().anyMatch(k -> k.contains("soldering")) && identityTokens.contains("soldering"));
            case ACTUATOR -> listingRole == ListingRole.ACTUATOR || listingRole == ListingRole.MOTOR_DRIVER
                    || catName.contains("motor") || catName.contains("robotics");
            case ANY -> true;
        };
    }

    private static boolean matchesPhraseOrToken(String kw, String rawLower, Set<String> tokens, Set<String> catTokens) {
        if (kw.contains(" ")) {
            Pattern bounded = Pattern.compile("(?:^|[^a-z0-9])" + Pattern.quote(kw) + "(?:$|[^a-z0-9])");
            return bounded.matcher(rawLower).find();
        }
        if (tokens.contains(kw) || catTokens.contains(kw)) {
            return true;
        }
        // Prefix match only for longer unambiguous engineering identifiers (e.g., "ultrasonic", "dht" -> "dht22", "l298" -> "l298n")
        if (kw.length() >= 3 && !kw.equals("controller")) {
            for (String t : tokens) {
                if (t.startsWith(kw)) return true;
            }
        }
        return false;
    }

    private static Set<String> tokenize(String raw) {
        Set<String> tokens = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) return tokens;
        Matcher hm = HYPHENATED_TOKEN.matcher(raw);
        while (hm.find()) {
            tokens.add(hm.group());
        }
        for (String t : TOKEN_SPLIT.split(raw)) {
            if (!t.isBlank()) tokens.add(t);
        }
        return tokens;
    }

    private static boolean containsAny(Set<String> tokens, String... needles) {
        for (String n : needles) {
            if (tokens.contains(n)) return true;
        }
        return false;
    }

    private static boolean containsAny(Set<String> tokens, Set<String> needles) {
        for (String n : needles) {
            if (tokens.contains(n)) return true;
        }
        return false;
    }

    private static String normalize(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static void append(StringBuilder sb, String s) {
        if (s != null && !s.isBlank()) {
            sb.append(' ').append(s);
        }
    }
}
