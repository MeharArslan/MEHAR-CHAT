-- MEHAR CHAT schema. One-to-one only: a conversation IS a pair of users (user_a, user_b).

CREATE TABLE users (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  phone              text UNIQUE CHECK (phone ~ '^\+[1-9][0-9]{7,14}$'),
  phone_hash         bytea UNIQUE,                    -- sha256(E.164), contact discovery lookup
  phone_verified_at  timestamptz,                     -- reserved: ownership is NOT proven by admin approval
  display_name       text NOT NULL CHECK (char_length(display_name) BETWEEN 1 AND 60),
  about              text NOT NULL DEFAULT '' CHECK (char_length(about) <= 140),
  avatar_file        text,
  pin_hash           text,
  status             text NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','active','disabled','deleted')),
  failed_logins      int  NOT NULL DEFAULT 0,
  locked_until       timestamptz,
  next_device_number smallint NOT NULL DEFAULT 1,
  event_seq          bigint NOT NULL DEFAULT 0,
  last_seen_at       timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now(),
  CHECK (status = 'deleted' OR (phone IS NOT NULL AND phone_hash IS NOT NULL))
);

CREATE TABLE user_settings (
  user_id            uuid PRIMARY KEY REFERENCES users ON DELETE CASCADE,
  last_seen_visible  text NOT NULL DEFAULT 'chats' CHECK (last_seen_visible IN ('everyone','chats','nobody')),
  online_visible     text NOT NULL DEFAULT 'chats' CHECK (online_visible IN ('everyone','chats','nobody')),
  profile_visible    text NOT NULL DEFAULT 'everyone' CHECK (profile_visible IN ('everyone','chats','nobody')),
  read_receipts      boolean NOT NULL DEFAULT true
);

-- One-time codes an admin hands to a user.
CREATE TABLE activation_codes (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id    uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  purpose    text NOT NULL CHECK (purpose IN ('activate','new_device','recovery')),
  code_hash  bytea NOT NULL,
  expires_at timestamptz NOT NULL,
  used_at    timestamptz,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX one_open_code_per_user ON activation_codes (user_id) WHERE used_at IS NULL;

CREATE TABLE devices (
  id              uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id         uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  device_number   smallint NOT NULL CHECK (device_number BETWEEN 1 AND 127),
  suite           text NOT NULL CHECK (suite ~ '^[a-z0-9.-]{1,40}$'),  -- which E2EE protocol this phone speaks
  name            text NOT NULL CHECK (char_length(name) BETWEEN 1 AND 60),
  secret_hash     bytea NOT NULL,
  created_at      timestamptz NOT NULL DEFAULT now(),
  last_active_at  timestamptz NOT NULL DEFAULT now(),
  revoked_at      timestamptz,
  UNIQUE (user_id, device_number)
);
CREATE INDEX devices_active ON devices (user_id) WHERE revoked_at IS NULL;

CREATE TABLE device_tokens (
  device_id  uuid PRIMARY KEY REFERENCES devices ON DELETE CASCADE,
  token      text NOT NULL UNIQUE,
  updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE authentication_sessions (
  id                 uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  device_id          uuid NOT NULL REFERENCES devices ON DELETE CASCADE,
  access_hash        bytea NOT NULL UNIQUE,
  access_expires_at  timestamptz NOT NULL,
  refresh_hash       bytea NOT NULL UNIQUE,
  prev_refresh_hash  bytea,
  rotated_at         timestamptz,
  expires_at         timestamptz NOT NULL,
  revoked_at         timestamptz,
  created_at         timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX sessions_device ON authentication_sessions (device_id);
CREATE INDEX sessions_prev ON authentication_sessions (prev_refresh_hash);

-- PUBLIC keys only, stored as opaque bytes: the server does not know or parse any E2EE protocol.
-- Private keys and ratchet sessions never leave the phone.
CREATE TABLE encryption_identity_keys (
  device_id  uuid PRIMARY KEY REFERENCES devices ON DELETE CASCADE,
  data       bytea NOT NULL
);
CREATE TABLE encryption_pre_keys (
  device_id  uuid NOT NULL REFERENCES devices ON DELETE CASCADE,
  one_time   boolean NOT NULL,        -- true: handed out once, then erased. false: reusable fallback, one per slot
  slot       text NOT NULL,
  key_id     text NOT NULL,
  data       bytea NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (device_id, one_time, slot, key_id)
);

CREATE TABLE conversations (
  id         uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_a     uuid NOT NULL REFERENCES users,
  user_b     uuid NOT NULL REFERENCES users,
  last_seq   bigint NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  CHECK (user_a < user_b),
  UNIQUE (user_a, user_b)
);
CREATE INDEX conversations_b ON conversations (user_b);

-- Per-person view of the pair. The trigger makes a third member impossible at database level.
CREATE TABLE conversation_members (
  conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
  user_id         uuid NOT NULL REFERENCES users,
  last_read_seq   bigint NOT NULL DEFAULT 0,
  cleared_seq     bigint NOT NULL DEFAULT 0,
  pinned_at       timestamptz,
  archived        boolean NOT NULL DEFAULT false,
  muted_until     timestamptz,
  PRIMARY KEY (conversation_id, user_id)
);
CREATE INDEX members_user ON conversation_members (user_id);
CREATE FUNCTION enforce_pair_member() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM conversations c WHERE c.id = NEW.conversation_id AND NEW.user_id IN (c.user_a, c.user_b)) THEN
    RAISE EXCEPTION 'group conversations are not allowed' USING ERRCODE = 'check_violation';
  END IF;
  RETURN NEW;
END $$;
CREATE TRIGGER pair_only BEFORE INSERT OR UPDATE OF conversation_id, user_id ON conversation_members
  FOR EACH ROW EXECUTE FUNCTION enforce_pair_member();
CREATE FUNCTION freeze_pair() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'conversation members cannot change' USING ERRCODE = 'check_violation'; END $$;
CREATE TRIGGER pair_frozen BEFORE UPDATE OF user_a, user_b ON conversations
  FOR EACH ROW EXECUTE FUNCTION freeze_pair();

-- Metadata only. id is generated on the phone, which is what makes retries idempotent.
CREATE TABLE messages (
  id              uuid PRIMARY KEY,
  conversation_id uuid NOT NULL REFERENCES conversations ON DELETE CASCADE,
  sender_id       uuid NOT NULL REFERENCES users,
  sender_device   uuid REFERENCES devices ON DELETE SET NULL,
  seq             bigint NOT NULL,
  kind            text NOT NULL CHECK (kind IN ('message','edit','reaction')),
  target_id       uuid REFERENCES messages ON DELETE CASCADE,
  created_at      timestamptz NOT NULL DEFAULT now(),
  deleted_at      timestamptz,
  UNIQUE (conversation_id, seq),
  CHECK ((kind = 'message') = (target_id IS NULL))
);
CREATE INDEX messages_target ON messages (target_id) WHERE target_id IS NOT NULL;
CREATE INDEX messages_created ON messages (created_at);

-- Ciphertext, one row per receiving device. Deleted as soon as that device confirms it.
CREATE TABLE message_envelopes (
  message_id uuid NOT NULL REFERENCES messages ON DELETE CASCADE,
  device_id  uuid NOT NULL REFERENCES devices ON DELETE CASCADE,
  type       smallint NOT NULL CHECK (type BETWEEN 0 AND 255),   -- defined by the E2EE protocol, opaque here
  ciphertext bytea NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (message_id, device_id)
);
CREATE INDEX envelopes_device ON message_envelopes (device_id);

CREATE TABLE message_receipts (
  message_id   uuid NOT NULL REFERENCES messages ON DELETE CASCADE,
  user_id      uuid NOT NULL REFERENCES users,
  delivered_at timestamptz NOT NULL DEFAULT now(),
  read_at      timestamptz,
  PRIMARY KEY (message_id, user_id)
);

-- The emoji itself is inside the encrypted envelope; the server only knows who reacted.
CREATE TABLE message_reactions (
  message_id          uuid NOT NULL REFERENCES messages ON DELETE CASCADE,
  user_id             uuid NOT NULL REFERENCES users,
  reaction_message_id uuid NOT NULL REFERENCES messages ON DELETE CASCADE,
  PRIMARY KEY (message_id, user_id)
);

-- Encrypted files. Key, name and mime type travel inside the message envelope.
CREATE TABLE attachments (
  id          uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id    uuid NOT NULL REFERENCES users,
  size        bigint NOT NULL CHECK (size > 0),
  sha256      bytea NOT NULL,
  complete    boolean NOT NULL DEFAULT false,
  created_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX attachments_owner ON attachments (owner_id);
CREATE INDEX attachments_created ON attachments (created_at);
CREATE TABLE message_attachments (
  message_id    uuid NOT NULL REFERENCES messages ON DELETE CASCADE,
  attachment_id uuid NOT NULL REFERENCES attachments ON DELETE CASCADE,
  PRIMARY KEY (message_id, attachment_id)
);
CREATE INDEX message_attachments_file ON message_attachments (attachment_id);

CREATE TABLE blocked_users (
  blocker_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  blocked_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (blocker_id, blocked_id),
  CHECK (blocker_id <> blocked_id)
);
CREATE INDEX blocked_by ON blocked_users (blocked_id);

-- Ordered per-user change feed (receipts, deletes, settings) so a phone catches up after being offline.
CREATE TABLE user_events (
  user_id    uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  seq        bigint NOT NULL,
  type       text NOT NULL,
  payload    jsonb NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, seq)
);
CREATE INDEX user_events_created ON user_events (created_at);

CREATE TABLE contact_lookup_usage (
  user_id uuid NOT NULL REFERENCES users ON DELETE CASCADE,
  day     date NOT NULL,
  count   int  NOT NULL,
  PRIMARY KEY (user_id, day)
);

CREATE TABLE admins (
  id            uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  username      text NOT NULL UNIQUE,
  password_hash text NOT NULL,
  role          text NOT NULL CHECK (role IN ('owner','operator','viewer')),
  disabled      boolean NOT NULL DEFAULT false,
  failed_logins int NOT NULL DEFAULT 0,
  locked_until  timestamptz,
  created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE admin_sessions (
  token_hash bytea PRIMARY KEY,
  admin_id   uuid NOT NULL REFERENCES admins ON DELETE CASCADE,
  expires_at timestamptz NOT NULL
);

CREATE TABLE audit_logs (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  actor      text NOT NULL,          -- 'admin:<username>', 'user:<uuid>', 'cli', 'system'
  action     text NOT NULL,
  subject    text,
  detail     jsonb NOT NULL DEFAULT '{}',
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX audit_created ON audit_logs (created_at);
