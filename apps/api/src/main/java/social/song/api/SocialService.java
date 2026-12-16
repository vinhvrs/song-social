package social.song.api;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
class SocialService {
    private static final UUID MAX_UUID = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
    private final AccountRepository accounts;
    private final TrackRepository tracks;
    private final PassageRepository passages;
    private final PostRepository posts;
    private final CommentRepository comments;
    private final MessageRepository messages;
    private final FollowRepository follows;
    private final LikeRepository likes;
    private final SaveRepository saves;
    private final PasswordEncoder passwords;
    private final ApiMapper mapper;
    private final ApplicationEventPublisher events;
    private final PreviewAccess access;

    SocialService(AccountRepository accounts, TrackRepository tracks, PassageRepository passages, PostRepository posts,
                  CommentRepository comments, MessageRepository messages, FollowRepository follows, LikeRepository likes, SaveRepository saves,
                  PasswordEncoder passwords, ApiMapper mapper, ApplicationEventPublisher events, PreviewAccess access) {
        this.accounts=accounts; this.tracks=tracks; this.passages=passages; this.posts=posts; this.comments=comments;
        this.messages=messages; this.follows=follows; this.likes=likes; this.saves=saves; this.passwords=passwords; this.mapper=mapper; this.events=events; this.access=access;
    }

    static UUID viewer(Authentication authentication) {
        return authentication == null || authentication instanceof AnonymousAuthenticationToken ? null : UUID.fromString(authentication.getName());
    }
    static UUID requireUser(UUID user) {
        if (user == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Đăng nhập để tiếp tục.");
        return user;
    }
    private Account account(UUID id) { return accounts.findById(id).orElseThrow(() -> missing("Người dùng")); }
    private Account account(String handle) { return accounts.findByHandle(handle).orElseThrow(() -> missing("Người dùng")); }
    private SocialPost lockPost(UUID id) { return posts.lockById(id).orElseThrow(() -> missing("Bài đăng")); }
    private static ResponseStatusException missing(String label) { return new ResponseStatusException(HttpStatus.NOT_FOUND, label + " không tồn tại."); }
    private static ResponseStatusException invalid(String message) { return new ResponseStatusException(HttpStatus.BAD_REQUEST, message); }

    Views.User me(UUID viewer) { return viewer == null ? null : mapper.user(account(viewer), viewer); }
    Views.User profile(String handle, UUID viewer) { return mapper.user(account(handle), viewer); }
    long reviewedPassages() { return passages.countByVerification("REVIEWED"); }

    @Transactional
    UUID register(String handle, String displayName, String email, String password) {
        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) throw invalid("Mật khẩu tối đa 72 byte UTF-8.");
        if (accounts.existsByHandle(handle) || accounts.existsByEmail(normalizedEmail))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tên người dùng hoặc email đã được sử dụng.");
        Account account = new Account();
        account.handle = handle; account.displayName = displayName.strip(); account.email = normalizedEmail;
        account.passwordHash = passwords.encode(password);
        accounts.saveAndFlush(account);
        return account.id;
    }

    Views.Page<Views.Post> feed(String tab, int limit, String before, UUID viewer) {
        if (!Set.of("discover", "following").contains(tab)) throw invalid("Tab không hợp lệ.");
        Cursor cursor = cursor(before);
        List<SocialPost> rows = tab.equals("following")
                ? posts.followingFeed(requireUser(viewer), cursor.time(), cursor.id(), PageRequest.of(0, limit + 1))
                : posts.feed(cursor.time(), cursor.id(), PageRequest.of(0, limit + 1));
        boolean more = rows.size() > limit;
        List<SocialPost> page = more ? rows.subList(0, limit) : rows;
        String next = more ? page.getLast().createdAt + "~" + page.getLast().id : null;
        return new Views.Page<>(mapper.posts(page, viewer), next);
    }

    private record Cursor(Instant time, UUID id) {}
    private static Cursor cursor(String before) {
        Instant boundary = Instant.now().plusSeconds(60);
        UUID boundaryId = MAX_UUID;
        if (before != null && !before.isBlank()) {
            try {
                String[] cursor = before.split("~", -1);
                if (cursor.length > 2) throw new IllegalArgumentException();
                boundary = Instant.parse(cursor[0]);
                boundaryId = cursor.length == 2 ? UUID.fromString(cursor[1]) : MAX_UUID;
            } catch (DateTimeParseException | IllegalArgumentException error) { throw invalid("Con trỏ phân trang không hợp lệ."); }
        }
        return new Cursor(boundary, boundaryId);
    }

    Views.Page<Views.Post> profilePosts(String handle, UUID viewer) {
        return new Views.Page<>(mapper.posts(posts.findByAuthorIdOrderByCreatedAtDesc(account(handle).id, PageRequest.of(0, 50)), viewer), null);
    }
    Views.Page<Views.Post> library(UUID viewer) {
        return new Views.Page<>(mapper.posts(posts.saved(requireUser(viewer), PageRequest.of(0, 50)), viewer), null);
    }
    Views.Catalog tracks(String query, String genre) {
        String q = query.strip();
        String pattern = "%" + q.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        var page = PageRequest.of(0, 30);
        var items = q.isEmpty() && genre.isEmpty()
                ? tracks.findAllByOrderByTitleAsc(page)
                : tracks.search(pattern, genre, page);
        return new Views.Catalog(items.stream().map(mapper::track).toList(),
                q.isEmpty() && genre.isEmpty() ? tracks.genres() : List.of());
    }
    Views.Search search(String query) {
        String q = LyricNormalizer.normalize(query);
        if (q.isEmpty()) return new Views.Search(List.of(), "Viết điều bạn muốn nói để tìm câu hát đã được kiểm chứng.");
        List<Views.Match> matches = passages.findTop20ByVerificationAndNormalizedTextOrderByIdAsc("REVIEWED", q)
                .stream().filter(p -> p.recordingChecked && p.reviewedAt != null && LyricNormalizer.normalize(p.text).equals(q))
                .map(p -> new Views.Match(mapper.passage(p), "EXACT", 1.0)).toList();
        return new Views.Search(matches, matches.isEmpty()
                ? "Chưa có đoạn lời đã kiểm chứng khớp nguyên câu này. Hãy giữ câu chữ của bạn hoặc chọn một bài nhạc để chia sẻ."
                : null);
    }
    List<Views.User> suggestions(int limit, UUID viewer) {
        List<Account> candidates = accounts.findAllByOrderByCreatedAtAsc(PageRequest.of(0, limit + 1)).stream()
                .filter(a -> !a.id.equals(viewer)).limit(limit).toList();
        return mapper.users(candidates, viewer);
    }

    @Transactional
    Views.User updateProfile(UUID viewer, String displayName, String bio) {
        Account a = account(requireUser(viewer));
        a.displayName = displayName.strip(); a.bio = bio.strip();
        return mapper.user(accounts.saveAndFlush(a), viewer);
    }

    @Transactional
    Views.Post createPost(UUID viewer, String caption, UUID trackId, UUID passageId) {
        requireUser(viewer);
        if (caption.isBlank() && passageId == null) throw invalid("Viết một lời chia sẻ hoặc chọn đoạn lời.");
        SocialPost post = new SocialPost();
        post.author = account(viewer); post.caption = caption.strip();
        Attachment music = attachment(trackId, passageId);
        post.track = music.track();
        post.passage = music.passage();
        posts.saveAndFlush(post);
        return mapper.posts(List.of(post), viewer).getFirst();
    }

    @Transactional
    void deletePost(UUID viewer, UUID postId) {
        requireUser(viewer);
        SocialPost post = lockPost(postId);
        if (!post.author.getId().equals(viewer)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Chỉ tác giả được xoá bài đăng.");
        posts.delete(post);
        posts.flush();
    }

    @Transactional
    Map<String, Object> like(UUID viewer, UUID postId, boolean enabled) {
        requireUser(viewer); lockPost(postId);
        Optional<PostLike> existing = likes.findByUserIdAndPostId(viewer, postId);
        if (enabled && existing.isEmpty()) {
            PostLike like = new PostLike(); like.userId = viewer; like.postId = postId; likes.saveAndFlush(like);
        } else if (!enabled && existing.isPresent()) { likes.delete(existing.get()); likes.flush(); }
        return Map.of("liked", enabled, "likesCount", likes.countByPostId(postId));
    }
    @Transactional
    void save(UUID viewer, UUID postId, boolean enabled) {
        requireUser(viewer); lockPost(postId);
        Optional<SavedPost> existing = saves.findByUserIdAndPostId(viewer, postId);
        if (enabled && existing.isEmpty()) {
            SavedPost saved = new SavedPost(); saved.userId = viewer; saved.postId = postId; saves.saveAndFlush(saved);
        } else if (!enabled && existing.isPresent()) { saves.delete(existing.get()); saves.flush(); }
    }
    Views.Page<Views.CommentView> comments(UUID postId, UUID viewer, String before) {
        if (!posts.existsById(postId)) throw missing("Bài đăng");
        Cursor cursor = cursor(before);
        var rows = comments.page(postId, cursor.time(), cursor.id(), PageRequest.of(0, 31));
        boolean more = rows.size() > 30;
        var page = more ? rows.subList(0, 30) : rows;
        String next = more ? page.getLast().createdAt + "~" + page.getLast().id : null;
        return new Views.Page<>(mapper.comments(page.reversed(), viewer), next);
    }
    private record Attachment(MusicTrack track, LyricPassage passage) {}
    private Attachment attachment(UUID trackId, UUID passageId) {
        if (trackId == null) {
            if (passageId != null) throw invalid("Chọn bản thu của đoạn lời.");
            return new Attachment(null, null);
        }
        MusicTrack track = tracks.findById(trackId).orElseThrow(() -> missing("Bài nhạc"));
        if (passageId == null) return new Attachment(track, null);
        LyricPassage passage = passages.findByIdAndVerification(passageId, "REVIEWED")
                .orElseThrow(() -> missing("Đoạn lời đã kiểm chứng"));
        if (!passage.track.getId().equals(trackId) || !passage.recordingChecked || passage.reviewedAt == null)
            throw invalid("Đoạn lời không thuộc bản thu đã chọn.");
        return new Attachment(track, passage);
    }

    private static String replyBody(String body, UUID trackId) {
        String text = body == null ? "" : body.strip();
        if (text.isEmpty() && trackId == null) throw invalid("Viết nội dung hoặc chọn một bài nhạc.");
        return text;
    }

    @Transactional
    Views.CommentView comment(UUID viewer, UUID postId, String body, UUID trackId, UUID passageId) {
        requireUser(viewer);
        String text = replyBody(body, trackId);
        Attachment music = attachment(trackId, passageId);
        Comment comment = new Comment();
        comment.author = account(viewer);
        comment.post = lockPost(postId);
        comment.body = text;
        comment.track = music.track();
        comment.passage = music.passage();
        comments.saveAndFlush(comment);
        return mapper.comments(List.of(comment), viewer).getFirst();
    }

    List<Views.Conversation> inbox(UUID viewer) {
        var latest = messages.inbox(requireUser(viewer));
        var partnerIds = latest.stream().map(message -> message.senderId.equals(viewer)
                ? message.recipientId : message.senderId).toList();
        var people = new HashMap<UUID, Views.User>();
        mapper.users(accounts.findAllById(partnerIds), viewer)
                .forEach(person -> people.put(person.id(), person));
        return latest.stream().map(message -> new Views.Conversation(
                people.get(message.senderId.equals(viewer) ? message.recipientId : message.senderId),
                message.createdAt)).toList();
    }

    Views.Thread thread(UUID viewer, String handle, String before) {
        Account partner = messagePartner(viewer, handle);
        Cursor cursor = cursor(before);
        var rows = messages.thread(viewer, partner.id, cursor.time(), cursor.id(), PageRequest.of(0, 31));
        boolean more = rows.size() > 30;
        var page = more ? rows.subList(0, 30) : rows;
        String next = more ? page.getLast().createdAt + "~" + page.getLast().id : null;
        return new Views.Thread(mapper.user(partner, viewer),
                page.reversed().stream().map(this::messageView).toList(), next);
    }

    record SendResult(Views.Message message, boolean created) {}

    @Transactional
    SendResult message(UUID viewer, String handle, String body, UUID trackId, UUID passageId, UUID clientMessageId) {
        Account partner = messagePartner(viewer, handle);
        if (!partner.loginEnabled || !access.allows(partner.id)) throw invalid("Tài khoản này không nhận tin nhắn.");
        String text = replyBody(body, trackId);
        attachment(trackId, passageId);
        // Legacy clients omit the key: each such POST is a new send.
        UUID request = clientMessageId == null ? UUID.randomUUID() : clientMessageId;
        boolean created = messages.insertOnce(UUID.randomUUID(), viewer, partner.id, text,
                trackId, passageId, request, Instant.now()) == 1;
        DirectMessage saved = messages.findBySenderIdAndClientMessageId(viewer, request).orElseThrow();
        if (!saved.recipientId.equals(partner.id) || !saved.body.equals(text)
                || !Objects.equals(trackId, saved.track == null ? null : saved.track.getId())
                || !Objects.equals(passageId, saved.passage == null ? null : saved.passage.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Mã gửi đã được dùng cho một tin nhắn khác.");
        }
        if (created) events.publishEvent(new ChatSocket.MessageCommitted(viewer, partner.id));
        return new SendResult(messageView(saved), created);
    }

    private Account messagePartner(UUID viewer, String handle) {
        requireUser(viewer);
        Account partner = account(handle);
        if (viewer.equals(partner.id)) throw invalid("Bạn không thể nhắn tin cho chính mình.");
        return partner;
    }

    private Views.Message messageView(DirectMessage message) {
        return new Views.Message(message.id, message.senderId, message.body, message.createdAt,
                message.track == null ? null : mapper.track(message.track), mapper.passage(message.passage));
    }

    @Transactional
    Views.User follow(UUID viewer, UUID target, boolean enabled) {
        requireUser(viewer);
        if (viewer.equals(target)) throw invalid("Bạn không thể theo dõi chính mình.");
        Account other = accounts.lockById(target).orElseThrow(() -> missing("Người dùng"));
        Optional<Follow> existing = follows.findByFollowerIdAndFollowingId(viewer, target);
        if (enabled && existing.isEmpty()) {
            Follow follow = new Follow(); follow.followerId=viewer; follow.followingId=target; follows.saveAndFlush(follow);
        } else if (!enabled && existing.isPresent()) { follows.delete(existing.get()); follows.flush(); }
        return mapper.user(other, viewer);
    }
}
