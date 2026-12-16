ALTER TABLE comments ADD COLUMN track_id UUID REFERENCES music_tracks(id);
ALTER TABLE comments ADD COLUMN passage_id UUID REFERENCES lyric_passages(id);
ALTER TABLE comments ADD CONSTRAINT comment_content CHECK (TRIM(body) <> '' OR track_id IS NOT NULL);
ALTER TABLE comments ADD CONSTRAINT comment_passage_track CHECK (passage_id IS NULL OR track_id IS NOT NULL);

DROP INDEX idx_comments_post;
CREATE INDEX idx_comments_post ON comments(post_id, created_at DESC, id DESC);

CREATE TABLE direct_messages (
    id UUID PRIMARY KEY,
    sender_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    recipient_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    body VARCHAR(1000) NOT NULL,
    track_id UUID REFERENCES music_tracks(id),
    passage_id UUID REFERENCES lyric_passages(id),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    CONSTRAINT message_distinct_people CHECK (sender_id <> recipient_id),
    CONSTRAINT message_content CHECK (TRIM(body) <> '' OR track_id IS NOT NULL),
    CONSTRAINT message_passage_track CHECK (passage_id IS NULL OR track_id IS NOT NULL)
);
CREATE INDEX idx_messages_sender ON direct_messages(sender_id, recipient_id, created_at DESC, id DESC);
CREATE INDEX idx_messages_recipient ON direct_messages(recipient_id, sender_id, created_at DESC, id DESC);
