-- Extra privacy switches for people the admin chose on the server (mehar-chat special <phone> on).
ALTER TABLE users ADD COLUMN special_privacy boolean NOT NULL DEFAULT false;
ALTER TABLE user_settings ADD COLUMN typing_visible boolean NOT NULL DEFAULT true;
-- Codes are now six digits, so wrong tries are counted and end the code.
ALTER TABLE activation_codes ADD COLUMN tries smallint NOT NULL DEFAULT 0;
-- For everyone else "online" follows "last seen" from now on.
UPDATE user_settings SET online_visible = last_seen_visible;
