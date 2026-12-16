# Deployment and operating boundaries

[System architecture and schema](architecture.md) · [Database backup/restore runbook](database-recovery.md) · [Public preview with four editor accounts](restricted-preview.md)

## What a web preview contains

A Vercel project rooted at `apps/web` can build without any application secrets. Without `BACKEND_URL`, it deliberately shows a labelled read-only sample community and the visible YouTube player. Registration, publishing, following, reactions and saving require the real API; a preview does not fake those writes.

This is useful for reviewing layout and interaction design. It is not a deployed multi-user backend.

## Full stack deployment

For a public test link with only four authorized editors, follow [restricted preview setup](restricted-preview.md). Do not connect the public preview to a database holding real production data.

1. Provision a dedicated PostgreSQL database for the intended environment.
2. Build/deploy `apps/api/Dockerfile` on a Java/container host and supply `DATABASE_URL` (JDBC URL), `DATABASE_USERNAME`, `DATABASE_PASSWORD` and `SESSION_COOKIE_SECURE=true` behind HTTPS. `PORT` defaults to 8080; `DATABASE_POOL_SIZE` defaults to 5.
3. The API applies Flyway migrations at startup. Give the migration role the required schema privileges; for a larger deployment, separate migration and runtime roles and run migrations once in the release process.
4. Configure the web's server-only `BACKEND_URL` with the API URL. Keep browser calls on `/api/v1`; session cookies remain on the web origin. The API need not be exposed through a browser CORS policy.
5. Build the web from the same reviewed Git commit. Use a dedicated database for previews; never point test deployments or the smoke script at production data.
6. Verify registration, login, publish, follow, saved library, private playlists, direct messaging, logout and session behavior through the final HTTPS URL. Verify that unauthorized users cannot delete another author's post.

Docker Compose binds both the web and the Java API to `127.0.0.1`. The Java port accepts the local browser’s WebSocket connection. PostgreSQL stays on the internal Docker network.

## Rolling out retry-safe messaging

Deploy the API first and let Flyway apply `V4__message_retries.sql` before updating the web. Existing messages do not need backfilling. Older web clients still work but cannot prevent duplicate POSTs. Do not deploy the new web against an old API: it rejects unknown JSON fields. To roll back, revert the web first; the additive database change can stay in place.

On a disposable stack, verify the migration and participant notifications with `python scripts/smoke-api.py --websocket-origin http://127.0.0.1:3000` (install `websockets==15.0.1`, configure that origin and the local socket URL). The test sends concurrent requests from two sessions of the same account and checks conflicts, sender isolation and the absence of duplicate socket events. Never target a production database.

To exercise the actual lost-response path, run the production web build at `http://127.0.0.1:3000` connected to the disposable API with demo tracks and WebSockets enabled. In a Python virtual environment:

```sh
python -m pip install playwright==1.62.0
python -m playwright install chromium
python scripts/smoke-chat-browser.py
```

Alternatively set `CHROMIUM_EXECUTABLE` to a local Chromium binary instead of downloading a browser. The script creates two temporary accounts, a feed post and music messages. It drops a response after the API has accepted the first POST, retries in the same composer and then sends the same music intentionally as a new draft. It checks both browser sessions, HTTP status codes and WebSocket signals. Test data stays in the disposable database.

## Data and trust

- Keep `.env` files and licensed/private catalog files out of Git. The repo ignores `.env*`, `.data/` and `catalog-private/`.
- PostgreSQL holds accounts, social data, sessions and catalog metadata. Use backups appropriate to the data being stored and test restoration before relying on a production database.
- The included community content is fictional demo data; `_demo` accounts cannot authenticate. Set `SEED_DEMO=false` before a clean production start if no seed community is desired.
- Production starts with no reviewed lyric passages. Import only data for which permission and recording-specific review have been established. Python validation cannot verify the sound of a recording or confer usage rights.
- No third-party music API key, database credential or deployment token is bundled in source.

## Boundaries of v0.1

This is a working development release. Public signup operations still need email verification/recovery, abuse controls/rate limiting appropriate to the host, content reporting/moderation and an account deletion policy. Those are separate work items, not UI controls that silently do nothing.

Music playback remains subject to the source video's availability, embedding restrictions, browser autoplay rules and network conditions. The source link remains available if an embed cannot play. YouTube timing can be approximate; the exact same recording ID and stored boundaries are reused for preview and published passage playback.

## Chat WebSocket

Set `CHAT_WEBSOCKET_URL=wss://api.example.com/ws/messages` and `CHAT_WEBSOCKET_ORIGINS=https://web.example.com` on the Java API. The browser connects to the Java host directly. The proxy in front of that host must forward the WebSocket upgrade. Set exact browser origins, comma-separated when using multiple web environments. Keep `BACKEND_URL` configured on the web deployment for login, sending and fetching history.

Run one Java API instance for socket delivery. That instance holds the short-lived connection tickets and its active sockets. If the deployment later runs multiple instances, use shared ticket storage and cross-instance event delivery before relying on live notifications across instances.

The Java API sends an account-scoped signal after the message commits in PostgreSQL. Clients load the actual data through authenticated HTTP. They reconnect and reconcile history after a disconnect. If the socket is disabled or unavailable, the visible inbox and conversation continue checking by HTTP. Push notifications for closed tabs, semantic retrieval and dynamic YouTube Data API search remain in the backlog.
