ALTER TABLE app_account ALTER COLUMN id SET DEFAULT gen_random_uuid();
ALTER TABLE shared_snippet ALTER COLUMN id SET DEFAULT gen_random_uuid();
