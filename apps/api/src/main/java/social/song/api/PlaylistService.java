package social.song.api;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
class PlaylistService {
    private final PlaylistRepository playlists;
    private final PlaylistTrackRepository entries;
    private final TrackRepository tracks;
    private final ApiMapper mapper;

    PlaylistService(PlaylistRepository playlists, PlaylistTrackRepository entries,
                    TrackRepository tracks, ApiMapper mapper) {
        this.playlists = playlists;
        this.entries = entries;
        this.tracks = tracks;
        this.mapper = mapper;
    }

    List<Views.PlaylistSummary> list(UUID viewer) {
        return playlists.findByOwnerIdOrderByCreatedAtDescIdDesc(SocialService.requireUser(viewer)).stream()
                .map(playlist -> new Views.PlaylistSummary(playlist.id, playlist.name))
                .toList();
    }

    Views.Playlist get(UUID viewer, UUID id) {
        UUID owner = SocialService.requireUser(viewer);
        return view(playlists.findByIdAndOwnerId(id, owner).orElseThrow(PlaylistService::missing));
    }

    @Transactional
    Views.Playlist create(UUID viewer, String name) {
        Playlist playlist = new Playlist();
        playlist.ownerId = SocialService.requireUser(viewer);
        playlist.name = name.strip();
        playlists.save(playlist);
        return new Views.Playlist(playlist.id, playlist.name, List.of());
    }

    @Transactional
    Views.Playlist rename(UUID viewer, UUID id, String name) {
        Playlist playlist = lockOwned(viewer, id);
        playlist.name = name.strip();
        return view(playlist);
    }

    @Transactional
    void delete(UUID viewer, UUID id) {
        playlists.delete(lockOwned(viewer, id));
    }

    @Transactional
    Views.Playlist add(UUID viewer, UUID id, UUID trackId) {
        Playlist playlist = lockOwned(viewer, id);
        if (entries.findByPlaylistIdAndTrackId(id, trackId).isEmpty()) {
            PlaylistTrack entry = new PlaylistTrack();
            entry.playlistId = id;
            entry.track = tracks.findById(trackId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bài hát không tồn tại."));
            entry.position = entries.lastPosition(id) + 1;
            entries.save(entry);
        }
        return view(playlist);
    }

    @Transactional
    Views.Playlist remove(UUID viewer, UUID id, UUID trackId) {
        Playlist playlist = lockOwned(viewer, id);
        entries.findByPlaylistIdAndTrackId(id, trackId).ifPresent(entries::delete);
        return view(playlist);
    }

    private Playlist lockOwned(UUID viewer, UUID id) {
        return playlists.lockOwned(id, SocialService.requireUser(viewer)).orElseThrow(PlaylistService::missing);
    }

    private Views.Playlist view(Playlist playlist) {
        List<Views.Track> ordered = entries.findByPlaylistIdOrderByPositionAsc(playlist.id).stream()
                .map(entry -> mapper.track(entry.track))
                .toList();
        return new Views.Playlist(playlist.id, playlist.name, ordered);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Playlist không tồn tại.");
    }
}
