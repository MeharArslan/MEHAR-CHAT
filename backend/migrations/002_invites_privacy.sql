-- A user who may invite people from inside the app. This is not an administrator: it cannot disable, delete or read anything.
ALTER TABLE users ADD COLUMN can_invite boolean NOT NULL DEFAULT false;
ALTER TABLE user_settings ADD COLUMN about_visible text NOT NULL DEFAULT 'everyone' CHECK (about_visible IN ('everyone','chats','nobody'));
