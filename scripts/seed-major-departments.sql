-- PostgreSQL. Run with the application's schema on the search_path.
-- Safe to rerun. Existing departments and their status are preserved.
BEGIN;
INSERT INTO departments (name, active)
SELECT catalog.name, true
FROM (VALUES
    ('Emergency Department (ER / Casualty)'),
    ('Outpatient Department (OPD)'),
    ('Inpatient Wards & Critical Care (ICU)'),
    ('Operation Theatre (OT) & Anesthesiology'),
    ('Internal Medicine & General Surgery'),
    ('Neurology & Neurosurgery')
) AS catalog(name)
WHERE NOT EXISTS (
    SELECT 1 FROM departments existing WHERE lower(existing.name) = lower(catalog.name)
)
ON CONFLICT (name) DO NOTHING;
COMMIT;
