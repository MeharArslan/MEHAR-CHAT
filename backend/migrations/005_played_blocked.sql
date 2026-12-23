-- When the other person listened to a voice message.
ALTER TABLE message_receipts ADD COLUMN played_at timestamptz;
-- Written to someone who has blocked the writer: it keeps one tick, and the other person never gets or hears of it.
ALTER TABLE messages ADD COLUMN withheld boolean NOT NULL DEFAULT false;
