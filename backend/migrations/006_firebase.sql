-- Firebase (Google / email+password) login, so Mehar Chat shares one identity with monitoring, backup and the vault.
-- Existing phone + PIN accounts keep working unchanged; a Firebase account is identified by its Firebase uid instead.
ALTER TABLE users ADD COLUMN IF NOT EXISTS firebase_uid text UNIQUE;
ALTER TABLE users ADD COLUMN IF NOT EXISTS email        text;

-- The original table-level CHECK required a phone for every non-deleted user. Allow a Firebase-identified user instead.
ALTER TABLE users DROP CONSTRAINT IF EXISTS users_check;
ALTER TABLE users ADD CONSTRAINT users_identity_check
  CHECK (status = 'deleted'
         OR (phone IS NOT NULL AND phone_hash IS NOT NULL)
         OR firebase_uid IS NOT NULL);
