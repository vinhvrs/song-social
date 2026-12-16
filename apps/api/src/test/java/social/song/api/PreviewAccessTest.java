package social.song.api;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PreviewAccessTest {
    static final String VALID = "00000000-0000-4000-8000-000000000001,00000000-0000-4000-8000-000000000002,"
            + "00000000-0000-4000-8000-000000000003,00000000-0000-4000-8000-000000000004";
    private final AccountRepository accounts = mock(AccountRepository.class);

    @Test void rejectsMistypedModesAndIncompleteOrDuplicateLists() {
        for (String invalid : List.of("", VALID + ",", VALID.replace("0004", "0003"),
                VALID.replace("0004", "000x"), VALID.substring(0, VALID.lastIndexOf(',')))) {
            assertThatIllegalArgumentException().isThrownBy(() -> new PreviewAccess(accounts, "restricted-preview", invalid));
        }
        assertThatIllegalArgumentException().isThrownBy(() -> new PreviewAccess(accounts, "preview", ""));
        assertThatIllegalArgumentException().isThrownBy(() -> new PreviewAccess(accounts, "open", VALID));
    }

    @Test void validatesExistingEnabledEditorsAndNeverAllowsOthers() {
        var access = new PreviewAccess(accounts, "restricted-preview", VALID);
        var args = new DefaultApplicationArguments();
        when(accounts.findAllById(any())).thenReturn(List.of());
        assertThatIllegalStateException().isThrownBy(() -> access.run(args));

        var existing = List.of(VALID.split(",")).stream().map(id -> {
            Account account = new Account();
            account.id = UUID.fromString(id);
            account.handle = "editor";
            return account;
        }).toList();
        when(accounts.findAllById(any())).thenReturn(existing);
        existing.getLast().loginEnabled = false;
        assertThatIllegalStateException().isThrownBy(() -> access.run(args));
        existing.getLast().loginEnabled = true;
        access.run(args);
        assertThat(existing).allMatch(account -> access.allows(account.id));
        assertThat(access.allows(null)).isFalse();
        assertThat(access.allows(UUID.randomUUID())).isFalse();
        existing.getLast().handle = "persona_demo";
        assertThatIllegalStateException().isThrownBy(() -> access.run(args));
    }
}
