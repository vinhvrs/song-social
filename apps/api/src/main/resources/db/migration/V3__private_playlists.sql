CREATE TABLE playlists (
    id UUID PRIMARY KEY,
    owner_id UUID NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
    name VARCHAR(80) NOT NULL CHECK (TRIM(name) <> ''),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL
);
CREATE INDEX idx_playlists_owner ON playlists(owner_id, created_at DESC, id DESC);

CREATE TABLE playlist_tracks (
    id UUID PRIMARY KEY,
    playlist_id UUID NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
    track_id UUID NOT NULL REFERENCES music_tracks(id) ON DELETE CASCADE,
    position BIGINT NOT NULL CHECK (position > 0),
    UNIQUE (playlist_id, track_id),
    UNIQUE (playlist_id, position)
);
