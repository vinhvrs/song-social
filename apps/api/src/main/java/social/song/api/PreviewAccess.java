package social.song.api;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
class PreviewAccess implements ApplicationRunner {
    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private static final UUID ZERO = new UUID(0, 0);

    private final AccountRepository accounts;
    private final boolean restricted;
    private final Set<UUID> editors;

    PreviewAccess(AccountRepository accounts, @Value("${song.access-mode}") String mode,
                  @Value("${song.preview-editor-ids}") String ids) {
        this.accounts = accounts;
        restricted = switch (mode) {
            case "open" -> false;
            case "restricted-preview" -> true;
            default -> throw new IllegalArgumentException("SONG_ACCESS_MODE must be open or restricted-preview.");
        };
        if (!restricted && !ids.isBlank()) {
            throw new IllegalArgumentException("Clear SONG_PREVIEW_EDITOR_IDS before selecting open access.");
        }
        editors = restricted ? parseEditors(ids) : Set.of();
    }

    private static Set<UUID> parseEditors(String ids) {
        List<String> parts = Arrays.stream(ids.split(",", -1)).map(String::strip).toList();
        if (parts.size() != 4 || parts.stream().anyMatch(value -> !CANONICAL_UUID.matcher(value).matches())) {
            throw new IllegalArgumentException("Restricted preview needs exactly four distinct account UUIDs.");
        }
        Set<UUID> distinct = Set.copyOf(parts.stream().map(UUID::fromString).toList());
        if (distinct.size() != 4 || distinct.contains(ZERO)) {
            throw new IllegalArgumentException("Restricted preview needs exactly four distinct account UUIDs.");
        }
        return distinct;
    }

    boolean restricted() { return restricted; }
    boolean allows(UUID account) { return account != null && (!restricted || editors.contains(account)); }

    @Override public void run(ApplicationArguments ignored) {
        if (!restricted) return;
        List<Account> present = accounts.findAllById(editors);
        if (present.size() != 4 || present.stream().anyMatch(a -> !a.loginEnabled || a.handle.endsWith("_demo"))) {
            throw new IllegalStateException("Restricted preview requires four existing, enabled non-demo editor accounts.");
        }
    }
}
