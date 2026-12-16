package social.song.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/library/playlists")
class PlaylistController {
    private final PlaylistService service;

    PlaylistController(PlaylistService service) {
        this.service = service;
    }

    record Name(@NotBlank @Size(max = 80) String name) {}

    @GetMapping
    Views.Items<Views.PlaylistSummary> list(Authentication auth) {
        return new Views.Items<>(service.list(SocialService.viewer(auth)));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Views.Playlist create(@Valid @RequestBody Name input, Authentication auth) {
        return service.create(SocialService.viewer(auth), input.name());
    }

    @GetMapping("/{id}")
    Views.Playlist get(@PathVariable UUID id, Authentication auth) {
        return service.get(SocialService.viewer(auth), id);
    }

    @PatchMapping("/{id}")
    Views.Playlist rename(@PathVariable UUID id, @Valid @RequestBody Name input, Authentication auth) {
        return service.rename(SocialService.viewer(auth), id, input.name());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id, Authentication auth) {
        service.delete(SocialService.viewer(auth), id);
    }

    @PostMapping("/{id}/tracks/{trackId}")
    Views.Playlist add(@PathVariable UUID id, @PathVariable UUID trackId, Authentication auth) {
        return service.add(SocialService.viewer(auth), id, trackId);
    }

    @DeleteMapping("/{id}/tracks/{trackId}")
    Views.Playlist remove(@PathVariable UUID id, @PathVariable UUID trackId, Authentication auth) {
        return service.remove(SocialService.viewer(auth), id, trackId);
    }
}
