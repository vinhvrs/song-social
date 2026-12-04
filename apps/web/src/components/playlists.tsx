"use client";
import { useEffect, useState } from "react";
import { api, errorMessage, mutate } from "@/lib/api";
import type { Playlist, PlaylistSummary, Track } from "@/lib/types";
import { useTrackSearch } from "@/lib/use-track-search";
import { EmptyState, Icon } from "./ui";

const path = "/library/playlists";

export function Playlists({
  tracks,
  onPlay,
}: {
  tracks: Track[];
  onPlay: (playlist: Playlist, startAt: number) => void;
}) {
  const [items, setItems] = useState<PlaylistSummary[] | null>(null);
  const [playlist, setPlaylist] = useState<Playlist | null>(null);
  const [name, setName] = useState("");
  const [query, setQuery] = useState("");
  const [error, setError] = useState("");
  const [version, setVersion] = useState(0);
  const [busy, setBusy] = useState(false);
  const [adding, setAdding] = useState(false);
  const [editing, setEditing] = useState(false);
  const lookup = useTrackSearch(tracks, adding ? query : "", "", true);

  useEffect(() => {
    const controller = new AbortController();
    api<{ items: PlaylistSummary[] }>(path, { signal: controller.signal })
      .then((data) => {
        if (!controller.signal.aborted) setItems(data.items);
      })
      .catch((failure) => {
        if (!controller.signal.aborted) setError(errorMessage(failure));
      });
    return () => controller.abort();
  }, [version]);

  async function action(run: () => Promise<void>) {
    setBusy(true);
    setError("");
    try {
      await run();
    } catch (failure) {
      setError(errorMessage(failure));
    } finally {
      setBusy(false);
    }
  }

  function back() {
    setPlaylist(null);
    setEditing(false);
    setAdding(false);
    setQuery("");
    setName("");
    setError("");
  }

  const names = (
    <form
      className="playlist-form"
      onSubmit={(event) => {
        event.preventDefault();
        const title = name.trim();
        if (!title || busy) return;
        void action(async () => {
          const next = playlist
            ? await mutate<Playlist>(`${path}/${playlist.id}`, "PATCH", {
                name: title,
              })
            : await mutate<Playlist>(path, "POST", { name: title });
          setPlaylist(next);
          setItems((current) =>
            playlist
              ? (current ?? []).map((item) =>
                  item.id === next.id ? next : item,
                )
              : [next, ...(current ?? [])],
          );
          setEditing(false);
          setName("");
        });
      }}
    >
      <input
        aria-label="Tên playlist"
        placeholder="Tên playlist"
        maxLength={80}
        required
        value={name}
        onChange={(event) => setName(event.target.value)}
        disabled={busy}
      />
      <button className="primary-button" disabled={!name.trim() || busy}>
        {playlist ? "Lưu tên" : "Tạo playlist"}
      </button>
    </form>
  );

  async function changeTrack(trackId: string, method: "POST" | "DELETE") {
    if (!playlist) return;
    await action(async () => {
      setPlaylist(
        await mutate<Playlist>(
          `${path}/${playlist.id}/tracks/${trackId}`,
          method,
        ),
      );
    });
  }

  const selected = new Set(playlist?.tracks.map((track) => track.id));

  return (
    <section
      className="playlist-panel"
      aria-label="Playlist cá nhân"
      aria-busy={busy}
    >
      {error && (
        <p className="form-error" role="alert">
          {error}
        </p>
      )}
      {!playlist ? (
        <>
          <h2>Playlist cá nhân</h2>
          {items ? (
            <>
              {names}
              {items.length ? (
                <ul className="playlist-list">
                  {items.map((item) => (
                    <li key={item.id}>
                      <button
                        className="secondary-button"
                        disabled={busy}
                        onClick={() =>
                          void action(async () => {
                            setPlaylist(
                              await api<Playlist>(`${path}/${item.id}`),
                            );
                            setName("");
                          })
                        }
                      >
                        <Icon name="music" size={17} /> {item.name}
                      </button>
                    </li>
                  ))}
                </ul>
              ) : (
                <EmptyState
                  title="Chưa có playlist"
                  text="Đặt tên cho playlist đầu tiên rồi thêm bài hát bạn muốn nghe."
                />
              )}
            </>
          ) : error ? (
            <button
              className="secondary-button"
              onClick={() => {
                setError("");
                setVersion((current) => current + 1);
              }}
            >
              Thử lại
            </button>
          ) : (
            <p role="status">Đang tải playlist…</p>
          )}
        </>
      ) : (
        <>
          <button className="text-link" disabled={busy} onClick={back}>
            Tất cả playlist
          </button>
          <h2>{playlist.name}</h2>
          <div className="playlist-actions">
            <button
              className="primary-button"
              disabled={!playlist.tracks.length || busy}
              onClick={() => onPlay(playlist, 0)}
            >
              <Icon name="play" size={17} /> Phát playlist
            </button>
            <button
              className="secondary-button"
              disabled={busy}
              aria-expanded={adding}
              onClick={() => setAdding((current) => !current)}
            >
              <Icon name="plus" size={17} /> Thêm bài hát
            </button>
            <button
              className="secondary-button"
              disabled={busy}
              aria-expanded={editing}
              onClick={() => {
                setName(playlist.name);
                setEditing((current) => !current);
              }}
            >
              Đổi tên
            </button>
            <button
              className="secondary-button"
              disabled={busy}
              onClick={() => {
                if (!window.confirm(`Xoá playlist “${playlist.name}”?`)) return;
                void action(async () => {
                  await mutate<void>(`${path}/${playlist.id}`, "DELETE");
                  setItems((current) =>
                    (current ?? []).filter((item) => item.id !== playlist.id),
                  );
                  back();
                });
              }}
            >
              Xoá playlist
            </button>
          </div>
          {editing && names}
          {adding && (
            <div className="playlist-picker">
              <label className="search-box">
                <Icon name="search" size={17} />
                <input
                  aria-label="Tìm bài để thêm vào playlist"
                  placeholder="Tìm tên bài hát hoặc nghệ sĩ…"
                  value={query}
                  maxLength={120}
                  onChange={(event) => setQuery(event.target.value)}
                />
              </label>
              {lookup.loading ? (
                <p role="status">Đang tìm bài hát…</p>
              ) : lookup.error ? (
                <p className="form-error" role="alert">
                  {lookup.error}
                </p>
              ) : lookup.items.length ? (
                <ul className="playlist-tracks">
                  {lookup.items.map((track) => (
                    <li key={track.id}>
                      <span>
                        <strong>{track.title}</strong>
                        <small>{track.artist}</small>
                      </span>
                      <button
                        className="secondary-button"
                        disabled={busy || selected.has(track.id)}
                        aria-label={
                          selected.has(track.id)
                            ? `Đã thêm ${track.title}`
                            : `Thêm ${track.title}`
                        }
                        onClick={() => void changeTrack(track.id, "POST")}
                      >
                        {selected.has(track.id) ? "Đã thêm" : "Thêm"}
                      </button>
                    </li>
                  ))}
                </ul>
              ) : (
                <p className="muted">Chưa tìm thấy bài hát.</p>
              )}
            </div>
          )}
          {playlist.tracks.length ? (
            <ol className="playlist-tracks" aria-label="Bài hát trong playlist">
              {playlist.tracks.map((track, index) => (
                <li key={track.id}>
                  <button
                    className="text-link playlist-track"
                    disabled={busy}
                    onClick={() => onPlay(playlist, index)}
                  >
                    <Icon name="play" size={17} />
                    <span>
                      <strong>{track.title}</strong>
                      <small>{track.artist}</small>
                    </span>
                  </button>
                  <button
                    className="icon-button"
                    disabled={busy}
                    aria-label={`Bỏ ${track.title} khỏi playlist`}
                    onClick={() => void changeTrack(track.id, "DELETE")}
                  >
                    <Icon name="close" size={17} />
                  </button>
                </li>
              ))}
            </ol>
          ) : (
            <p className="muted">Playlist này chưa có bài hát.</p>
          )}
        </>
      )}
    </section>
  );
}
