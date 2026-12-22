-- True once the secret meets the password rules. Only then may a new phone sign in with number and password alone;
-- a short PIN still needs a one-time code on a new phone.
ALTER TABLE users ADD COLUMN password_login boolean NOT NULL DEFAULT false;
ALTER TABLE conversation_members ADD COLUMN marked_unread boolean NOT NULL DEFAULT false;
-- "Delete chat": out of this person's list until a new message comes. The other person keeps theirs.
ALTER TABLE conversation_members ADD COLUMN hidden boolean NOT NULL DEFAULT false;

-- Somebody typed a number and pressed "Get code". A person with the right to invite decides.
CREATE TABLE code_requests (
  phone      text PRIMARY KEY CHECK (phone ~ '^\+[1-9][0-9]{7,14}$'),
  name       text NOT NULL DEFAULT '' CHECK (char_length(name) <= 60),
  created_at timestamptz NOT NULL DEFAULT now()
);
-- Stack frames only. Never messages, numbers, keys or codes.
CREATE TABLE crash_reports (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  created_at timestamptz NOT NULL DEFAULT now(),
  app        text NOT NULL,
  phone_model text NOT NULL,
  android    text NOT NULL,
  trace      text NOT NULL
);
