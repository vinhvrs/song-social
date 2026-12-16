package social.song.api;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

interface AccountRepository extends JpaRepository<Account, UUID> {
    Optional<Account> findByEmail(String email);
    Optional<Account> findByHandle(String handle);
    boolean existsByEmail(String email);
    boolean existsByHandle(String handle);
    List<Account> findAllByOrderByCreatedAtAsc(Pageable page);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> lockById(@Param("id") UUID id);
}

interface TrackRepository extends JpaRepository<MusicTrack, UUID> {
    List<MusicTrack> findAllByOrderByTitleAsc(Pageable page);
    @Query("""
            select t from MusicTrack t
            where (:genre = '' or t.genre = :genre)
              and (lower(t.title) like lower(:pattern) escape '!' or lower(t.artist) like lower(:pattern) escape '!')
            order by t.title, t.id
            """)
    List<MusicTrack> search(@Param("pattern") String pattern, @Param("genre") String genre, Pageable page);

    @Query("select distinct t.genre from MusicTrack t order by t.genre")
    List<String> genres();
}

interface PassageRepository extends JpaRepository<LyricPassage, UUID> {
    @EntityGraph(attributePaths = {"track"})
    List<LyricPassage> findTop20ByVerificationAndNormalizedTextOrderByIdAsc(String verification, String normalizedText);
    long countByVerification(String verification);
    @EntityGraph(attributePaths = {"track"})
    Optional<LyricPassage> findByIdAndVerification(UUID id, String verification);
}

interface PostRepository extends JpaRepository<SocialPost, UUID> {
    @EntityGraph(attributePaths = {"author", "track", "passage", "passage.track"})
    @Query("select p from SocialPost p where p.createdAt < :before or (p.createdAt = :before and p.id < :beforeId) order by p.createdAt desc, p.id desc")
    List<SocialPost> feed(@Param("before") Instant before, @Param("beforeId") UUID beforeId, Pageable page);
    @EntityGraph(attributePaths = {"author", "track", "passage", "passage.track"})
    @Query("select p from SocialPost p where (p.createdAt < :before or (p.createdAt = :before and p.id < :beforeId)) and p.author.id in (select f.followingId from Follow f where f.followerId = :user) order by p.createdAt desc, p.id desc")
    List<SocialPost> followingFeed(@Param("user") UUID user, @Param("before") Instant before, @Param("beforeId") UUID beforeId, Pageable page);
    @EntityGraph(attributePaths = {"author", "track", "passage", "passage.track"})
    List<SocialPost> findByAuthorIdOrderByCreatedAtDesc(UUID authorId, Pageable page);
    @EntityGraph(attributePaths = {"author", "track", "passage", "passage.track"})
    @Query("select p from SocialPost p where p.id in (select s.postId from SavedPost s where s.userId = :user) order by p.createdAt desc, p.id desc")
    List<SocialPost> saved(@Param("user") UUID user, Pageable page);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from SocialPost p where p.id = :id")
    Optional<SocialPost> lockById(@Param("id") UUID id);
}

interface CommentRepository extends JpaRepository<Comment, UUID> {
    @EntityGraph(attributePaths = {"author", "track", "passage", "passage.track"})
    @Query("""
            select c from Comment c
            where c.post.id = :postId
              and (c.createdAt < :before or (c.createdAt = :before and c.id < :beforeId))
            order by c.createdAt desc, c.id desc
            """)
    List<Comment> page(@Param("postId") UUID postId, @Param("before") Instant before,
                       @Param("beforeId") UUID beforeId, Pageable page);
}

interface MessageRepository extends JpaRepository<DirectMessage, UUID> {
    // Let the unique constraint arbitrate simultaneous attempts, including across API processes.
    @Modifying
    @Query(value = """
            insert into direct_messages
                (id, sender_id, recipient_id, body, track_id, passage_id, client_message_id, created_at)
            values (:id, :sender, :recipient, :body, :track, :passage, :request, :createdAt)
            on conflict do nothing
            """, nativeQuery = true)
    int insertOnce(@Param("id") UUID id, @Param("sender") UUID sender, @Param("recipient") UUID recipient,
                   @Param("body") String body, @Param("track") UUID track, @Param("passage") UUID passage,
                   @Param("request") UUID request, @Param("createdAt") Instant createdAt);

    @EntityGraph(attributePaths = {"track", "passage", "passage.track"})
    Optional<DirectMessage> findBySenderIdAndClientMessageId(UUID senderId, UUID clientMessageId);

    @Query("""
            select m from DirectMessage m
            where (m.senderId = :viewer or m.recipientId = :viewer)
              and not exists (
                select 1 from DirectMessage newer
                where ((newer.senderId = m.senderId and newer.recipientId = m.recipientId)
                    or (newer.senderId = m.recipientId and newer.recipientId = m.senderId))
                  and (newer.createdAt > m.createdAt or (newer.createdAt = m.createdAt and newer.id > m.id))
              )
            order by m.createdAt desc, m.id desc
            """)
    List<DirectMessage> inbox(@Param("viewer") UUID viewer);

    @EntityGraph(attributePaths = {"track", "passage", "passage.track"})
    @Query("""
            select m from DirectMessage m
            where ((m.senderId = :viewer and m.recipientId = :partner)
                or (m.senderId = :partner and m.recipientId = :viewer))
              and (m.createdAt < :before or (m.createdAt = :before and m.id < :beforeId))
            order by m.createdAt desc, m.id desc
            """)
    List<DirectMessage> thread(@Param("viewer") UUID viewer, @Param("partner") UUID partner,
                               @Param("before") Instant before, @Param("beforeId") UUID beforeId, Pageable page);
}

interface FollowRepository extends JpaRepository<Follow, UUID> {
    Optional<Follow> findByFollowerIdAndFollowingId(UUID followerId, UUID followingId);
}
interface LikeRepository extends JpaRepository<PostLike, UUID> {
    Optional<PostLike> findByUserIdAndPostId(UUID userId, UUID postId);
    long countByPostId(UUID postId);
}
interface SaveRepository extends JpaRepository<SavedPost, UUID> {
    Optional<SavedPost> findByUserIdAndPostId(UUID userId, UUID postId);
}

interface PlaylistRepository extends JpaRepository<Playlist, UUID> {
    List<Playlist> findByOwnerIdOrderByCreatedAtDescIdDesc(UUID ownerId);
    Optional<Playlist> findByIdAndOwnerId(UUID id, UUID ownerId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Playlist p where p.id = :id and p.ownerId = :ownerId")
    Optional<Playlist> lockOwned(@Param("id") UUID id, @Param("ownerId") UUID ownerId);
}

interface PlaylistTrackRepository extends JpaRepository<PlaylistTrack, UUID> {
    @EntityGraph(attributePaths = {"track"})
    List<PlaylistTrack> findByPlaylistIdOrderByPositionAsc(UUID playlistId);
    Optional<PlaylistTrack> findByPlaylistIdAndTrackId(UUID playlistId, UUID trackId);

    @Query("select coalesce(max(t.position), 0) from PlaylistTrack t where t.playlistId = :playlistId")
    long lastPosition(@Param("playlistId") UUID playlistId);
}
