-- SlotWise demo data. Safe to run more than once. All demo passwords: Pass12345
CREATE EXTENSION IF NOT EXISTS pgcrypto;

INSERT INTO tenants (name, slug, created_at) VALUES
  ('Sharma Clinic', 'sharma-clinic', now()),
  ('FitZone Gym',   'fitzone-gym',   now())
ON CONFLICT (slug) DO NOTHING;

INSERT INTO users (name, email, password, role, tenant_id)
SELECT v.name, v.email, crypt('Pass12345', gen_salt('bf', 10)), v.role, t.id
FROM (VALUES
  ('Platform Admin', 'admin@test.com',     'SUPER_ADMIN',    NULL::text),
  ('Clinic Owner',   'owner1@test.com',    'BUSINESS_OWNER', 'sharma-clinic'),
  ('Asha Customer',  'customer1@test.com', 'CUSTOMER',       'sharma-clinic'),
  ('Ravi Customer',  'customer2@test.com', 'CUSTOMER',       'sharma-clinic'),
  ('Gym Owner',      'owner2@test.com',    'BUSINESS_OWNER', 'fitzone-gym'),
  ('Meera Customer', 'customer3@test.com', 'CUSTOMER',       'fitzone-gym')
) AS v(name, email, role, slug)
LEFT JOIN tenants t ON t.slug = v.slug
WHERE NOT EXISTS (SELECT 1 FROM users u WHERE u.email = v.email);

INSERT INTO resources (name, type, tenant_id)
SELECT v.name, v.type, t.id
FROM (VALUES
  ('Dr. Sharma',    'DOCTOR',  'sharma-clinic'),
  ('Dr. Rao',       'DOCTOR',  'sharma-clinic'),
  ('Trainer Arjun', 'TRAINER', 'fitzone-gym'),
  ('Studio A',      'ROOM',    'fitzone-gym')
) AS v(name, type, slug)
JOIN tenants t ON t.slug = v.slug
WHERE NOT EXISTS (SELECT 1 FROM resources r WHERE r.name = v.name AND r.tenant_id = t.id);

-- Mon-Fri, 09:00-17:00, 30-minute slots (slot_duration is stored in nanoseconds)
WITH new_rules AS (
  INSERT INTO availability_rules (resource_id, start_time, end_time, slot_duration)
  SELECT r.id, time '09:00', time '17:00', 1800000000000
  FROM resources r
  WHERE NOT EXISTS (SELECT 1 FROM availability_rules a WHERE a.resource_id = r.id)
  RETURNING id
)
INSERT INTO availability_rule_days (rule_id, day_of_week)
SELECT n.id, d.day
FROM new_rules n
CROSS JOIN (VALUES ('MONDAY'), ('TUESDAY'), ('WEDNESDAY'), ('THURSDAY'), ('FRIDAY')) AS d(day);

-- slots for the next 14 days (weekdays only)
INSERT INTO slots (resource_id, start_time, end_time, status, version)
SELECT r.id, s.t, s.t + interval '30 minutes', 'AVAILABLE', 0
FROM resources r
CROSS JOIN LATERAL (
  SELECT (current_date + g) + time '09:00' + k * interval '30 minutes' AS t
  FROM generate_series(1, 14) AS g, generate_series(0, 15) AS k
  WHERE extract(isodow FROM current_date + g) BETWEEN 1 AND 5
) s
ON CONFLICT (resource_id, start_time) DO NOTHING;