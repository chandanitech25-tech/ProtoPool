INSERT INTO equipment_categories (name)
SELECT seed.name FROM (
    SELECT 'Microcontrollers' AS name
    UNION ALL SELECT 'Single Board Computers' AS name
    UNION ALL SELECT 'Sensors' AS name
    UNION ALL SELECT 'Motors and Motor Drivers' AS name
    UNION ALL SELECT 'Robotics Kits' AS name
    UNION ALL SELECT 'IoT Modules' AS name
    UNION ALL SELECT '3D Printers' AS name
    UNION ALL SELECT 'Laboratory Equipment' AS name
    UNION ALL SELECT 'Prototyping Tools' AS name
    UNION ALL SELECT 'Power Supply and Batteries' AS name
    UNION ALL SELECT 'Communication Modules' AS name
    UNION ALL SELECT 'Other Equipment' AS name
) seed WHERE NOT EXISTS (SELECT 1 FROM equipment_categories existing WHERE existing.name = seed.name);
