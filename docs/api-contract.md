# Song Social v1 integration contract

Base path: `/api/v1`. Next.js proxies same-origin API requests to Java using `BACKEND_URL` (server-only). JSON for all requests. Session cookies are HttpOnly; mutations require `X-XSRF-TOKEN` from `GET /auth/csrf`. Browser requests use credentials: include. API errors: `{message: string}` with a suitable HTTP status. No localStorage auth token.

Preview access: if `GET /status` returns `registrationOpen: false`, visitors can read public content, registration and non-editor logins are disabled, and only the four server-configured accounts can take authenticated actions. The status response never includes editor IDs.

## Shared response types

User: `{id: string, handle: string, displayName: string, bio: string, avatarColor: string, followersCount: number, followingCount: number, following: boolean}`.

Track: `{id: string, title: string, artist: string, youtubeId: string, genre: string, color: string}`. IDs are UUID strings. YouTube IDs must be exactly 11 URL-safe characters. Use official visible embedded playback. Metadata seed is illustrative; no invented lyric verification.

Passage: `{id: string, track: Track, text: string, language: string, startMs: number, endMs: number, verification: "REVIEWED"}`. Search only returns reviewed passages with provenance and recording-specific boundaries; do not seed fabricated verified lyric/audio pairs.

Reviewed `Passage` values can include `credit: {text: string, url: string|null, licenseUrl: string|null} | null`. It is the same approved public credit on search results, posts, comments, and private-message attachments. Neither the permission-evidence URL nor the reviewer, raw provenance, or private lyric-source reference is sent. Legacy passages without explicitly published credit have `credit: null`.

Post: `{id: string, author: User, caption: string, track: Track, passage: Passage|null, createdAt: string, likesCount: number, commentsCount: number, liked: boolean, saved: boolean}`. ISO-8601 dates.

Comment gồm `{id: string, author: User, body: string, createdAt: string, track: Track|null, passage: Passage|null}`.

Message gồm `{id: string, senderId: string, body: string, createdAt: string, track: Track|null, passage: Passage|null}`.

## Routes

- `GET /status` -> `{status:"ok", reviewedPassages:number}`
- `GET /auth/csrf` -> `{token: string}` (and CSRF cookie)
- `GET /auth/me` -> `User | null`
- `POST /auth/register {handle, displayName, email, password}` -> User (201, logged in)
- `POST /auth/login {email, password}` -> User
- `POST /auth/logout` -> 204
- `GET /feed?tab=discover|following&limit=20&before=OPAQUE_CURSOR` -> `{items:Post[],nextCursor:string|null}`. Following requires login; discover is public.
- `POST /posts {caption, trackId, passageId?:string}` -> Post (201). Require caption or passage, max caption 2000.
- `DELETE /posts/{id}` -> 204; only author.
- `POST /posts/{id}/like` -> `{liked:true, likesCount:number}`; idempotent.
- `DELETE /posts/{id}/like` -> `{liked:false, likesCount:number}`.
- `POST /posts/{id}/save` -> 204; idempotent.
- `DELETE /posts/{id}/save` -> 204.
- `GET /posts/{id}/comments?before=OPAQUE_CURSOR` -> `{items:Comment[],nextCursor:string|null}`. Returns the latest 30 by default, ordered oldest to newest within the page.
- `POST /posts/{id}/comments {body?,trackId?,passageId?}` -> Comment (201). Requires text (max 1000 characters) or a track.
- `GET /messages` -> `{items:[{person:User,updatedAt:string}]}`. Requires login and lists only conversations involving the signed-in account, most recently active first.
- `POST /auth/chat-ticket` returns `{url,token}` for a signed-in session or 204 when sockets are disabled. The CSRF-protected ticket expires in 30 seconds and is single-use.
- `GET /ws/messages` upgrades with subprotocols `song-social.v1` and `ticket.<token>` from an allowed browser origin. The socket sends `ready` after registration and `messages.changed` only to the message participants. A client `ping` receives `pong` while the HTTP session remains valid.
- `GET /messages/{handle}?before=OPAQUE_CURSOR` -> `{person:User,items:Message[],nextCursor:string|null}`. Returns the latest 30 messages shared by the signed-in account and the named account, oldest to newest within the page.
- `POST /messages/{handle} {body?,trackId?,passageId?,clientMessageId?}` -> Message (201 for a new send, 200 for an identical retry). Requires text (max 1000 characters) or a track. Only the two participants can read the message. Demo accounts cannot receive messages.
  - Generate a random UUID `clientMessageId` per new send. After an uncertain response, retry with the same ID, recipient, trimmed body, track and passage. A unique database constraint on sender + ID handles concurrent attempts. Only the first insert emits `messages.changed`; a retry returns the existing Message without exposing the client key.
  - Reusing a key with a different valid recipient, body, track or passage returns 409. Another sender can safely use the same UUID. Omit the key only for legacy clients: each such POST is a new send.
  - The web client keeps the key in memory for the current composer. Closing it or reloading the page starts a new draft. After closing an unconfirmed draft, check the conversation before sending again.
- `GET /tracks?q=...&genre=...` -> `{items:Track[],genres:string[]}`. Searches title and artist across the entire catalog and returns up to 30 results. A request without either filter also returns all genre names.
- `GET /passages/search?q=...` -> `{items:[{passage:Passage,matchType:"EXACT",score:number}],message:string|null}`. Max q 240. Preserve negation and pronouns: v1 full-passage exact-normalized retrieval only; unsafe substring matches and automatic semantic equivalents are excluded. Empty reviewed catalog returns honest no-match.
- `GET /users?limit=5` -> `{items:User[]}` suggested people (exclude self)
- `GET /users/{handle}` -> User
- `GET /users/{handle}/posts` -> `{items:Post[],nextCursor:null}`
- `PATCH /users/me {displayName,bio}` -> User (max 60 / 280)
- `POST /users/{id}/follow` -> User (updated followed user); no self-follow, idempotent.
- `DELETE /users/{id}/follow` -> User
- `GET /library` -> `{items:Post[],nextCursor:null}` saved posts, requires login.

## Private playlists

All playlist operations require authentication. Requests for someone else’s playlist return 404. Tracks play in the order they were added.

- `GET /library/playlists` returns `{items:[{id:string,name:string}]}`.
- `POST /library/playlists {name}` returns the new playlist (201).
- `GET /library/playlists/{id}` returns `{id:string,name:string,tracks:Track[]}`.
- `PATCH /library/playlists/{id} {name}` returns the updated playlist. Names are trimmed and must contain 1–80 characters.
- `POST /library/playlists/{id}/tracks/{trackId}` adds a catalog track and returns the playlist. Adding a track again preserves its original position.
- `DELETE /library/playlists/{id}/tracks/{trackId}` removes the track and returns the playlist. Repeating the removal has no additional effect.
- `DELETE /library/playlists/{id}` deletes the playlist and returns 204.

## Initial delivery boundaries

Implement a genuine social vertical slice: account, feed, music post, reactions/comments, following/profile, saved posts, curated tracks, verified passage search & preview schema. Live delivery, notifications and semantic models remain in the backlog.

Default production catalog has ZERO reviewed lyric passages until the owner imports reviewed, licensed data. Clearly label demo/seed community content. Never fake successful writes or fall back to local storage when API is unavailable. A disconnected hosted preview may show an explicit read-only sample feed plus real YouTube player and disabled account/write actions.
