-- Existing rows and writes from older API versions have no key. NULL keys may repeat.
ALTER TABLE direct_messages ADD COLUMN client_message_id UUID;
ALTER TABLE direct_messages ADD CONSTRAINT uq_message_sender_request UNIQUE (sender_id, client_message_id);
