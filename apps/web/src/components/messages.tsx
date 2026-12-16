"use client";
import { useCallback, useEffect, useRef, useState } from "react";
import { ApiError, api, errorMessage, mutate } from "@/lib/api";
import { messageAttempt, type MessageAttempt } from "@/lib/message-attempt";
import { connectChatSocket } from "@/lib/chat-socket";
import type {
  Conversation,
  Message,
  Page,
  Passage,
  Track,
  User,
} from "@/lib/types";
import { Composer } from "./composer";
import { MusicAttachment } from "./music-attachment";
import { Avatar, EmptyState, Icon, postDate } from "./ui";

type Thread = Page<Message> & { person: User };
type Play = (
  track: Track,
  passage?: Passage | null,
  onPlayed?: () => void,
) => void;

const REFRESH_INTERVAL = 5_000;

function useVisibleRefresh(load: (signal: AbortSignal) => Promise<void>) {
  const request = useRef<() => void>(() => {});
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");

  useEffect(() => {
    let active: AbortController | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let disposed = false;
    let pending = false;
    let connected = false;
    let disconnect: (() => void) | undefined;

    async function run(interactive = false) {
      if (disposed || document.hidden) return;
      if (active) {
        pending = true;
        return;
      }
      clearTimeout(timer);
      const controller = new AbortController();
      active = controller;
      if (interactive) setLoading(true);
      try {
        await load(controller.signal);
        if (!controller.signal.aborted) setError("");
      } catch (failure) {
        if (!controller.signal.aborted) setError(errorMessage(failure));
      } finally {
        active = null;
        if (!disposed) {
          setLoading(false);
          if (pending) {
            pending = false;
            void run();
          } else if (!document.hidden) {
            timer = setTimeout(
              () => void run(),
              connected ? 60_000 : REFRESH_INTERVAL,
            );
          }
        }
      }
    }

    function onVisibilityChange() {
      if (document.hidden) {
        disconnect?.();
        disconnect = undefined;
        connected = false;
        clearTimeout(timer);
        return;
      }
      disconnect ??= connectChatSocket(
        () => {
          connected = true;
          // Reconcile HTTP history after the socket starts receiving updates.
          void run();
        },
        () => void run(),
        () => {
          connected = false;
          void run();
        },
      );
      void run();
    }

    request.current = () => void run(true);
    document.addEventListener("visibilitychange", onVisibilityChange);
    onVisibilityChange();
    return () => {
      disposed = true;
      disconnect?.();
      active?.abort();
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", onVisibilityChange);
    };
  }, [load]);

  return { loading, error, refresh: () => request.current() };
}

function mergeMessages(existing: Message[], additions: Message[]) {
  // Instant is UTC, but its fractional second can have different lengths.
  const key = (message: Message) =>
    message.createdAt.replace(
      /(?:\.(\d+))?Z$/,
      (_, fraction = "") => `.${fraction.padEnd(9, "0")}Z~${message.id}`,
    );
  const byId = new Map(existing.map((message) => [message.id, message]));
  for (const message of additions) byId.set(message.id, message);
  return [...byId.values()].sort((a, b) => {
    const first = key(a);
    const second = key(b);
    return first < second ? -1 : first > second ? 1 : 0;
  });
}

export function Messages({
  handle,
  user,
  tracks,
  onOpen,
  onCloseThread,
  onDiscover,
  onPlay,
}: {
  handle: string | null;
  user: User;
  tracks: Track[];
  onOpen: (handle: string) => void;
  onCloseThread: () => void;
  onDiscover: () => void;
  onPlay: Play;
}) {
  return handle ? (
    <MessageThread
      key={user.id + ":" + handle}
      {...{ handle, user, tracks, onCloseThread, onPlay }}
    />
  ) : (
    <Inbox onOpen={onOpen} onDiscover={onDiscover} />
  );
}

function Inbox({
  onOpen,
  onDiscover,
}: {
  onOpen: (handle: string) => void;
  onDiscover: () => void;
}) {
  const [conversations, setConversations] = useState<Conversation[] | null>(
    null,
  );
  const load = useCallback(async (signal: AbortSignal) => {
    const { items } = await api<{ items: Conversation[] }>("/messages", {
      signal,
    });
    if (!signal.aborted) setConversations(items);
  }, []);
  const { loading, error, refresh } = useVisibleRefresh(load);

  return (
    <section className="messages-panel" aria-label="Hộp thư">
      <div className="messages-heading">
        <h2>Hộp thư</h2>
        <button
          className="secondary-button"
          disabled={loading}
          onClick={refresh}
        >
          Làm mới hộp thư
        </button>
      </div>
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      {conversations?.length ? (
        <ul className="inbox-list">
          {conversations.map(({ person, updatedAt }) => (
            <li key={person.id}>
              <button
                className="inbox-person"
                onClick={() => onOpen(person.handle)}
              >
                <Avatar user={person} size="small" />
                <span>
                  <strong>{person.displayName}</strong>
                  <small>@{person.handle}</small>
                </span>
                <time dateTime={updatedAt}>{postDate(updatedAt)}</time>
              </button>
            </li>
          ))}
        </ul>
      ) : conversations ? (
        <EmptyState
          title="Chưa có cuộc trò chuyện"
          text="Mở hồ sơ của một người để nhắn tin hoặc gửi một bài nhạc."
          action={
            <button className="secondary-button" onClick={onDiscover}>
              Khám phá cộng đồng
            </button>
          }
        />
      ) : (
        !error && <p role="status">Đang tải hộp thư…</p>
      )}
    </section>
  );
}

function MessageThread({
  handle,
  user,
  tracks,
  onCloseThread,
  onPlay,
}: {
  handle: string;
  user: User;
  tracks: Track[];
  onCloseThread: () => void;
  onPlay: Play;
}) {
  const [thread, setThread] = useState<Thread | null>(null);
  const [historyError, setHistoryError] = useState("");
  const [loadingEarlier, setLoadingEarlier] = useState(false);
  const [composing, setComposing] = useState(false);
  const attempt = useRef<MessageAttempt | null>(null);
  const observed = useRef<Set<string> | null>(null);
  const path = `/messages/${encodeURIComponent(handle)}`;

  const load = useCallback(
    async (signal: AbortSignal) => {
      const latest = await api<Thread>(path, { signal });
      const previous = observed.current;
      const pages = [latest.items];
      let cursor = latest.nextCursor;
      let page = latest;

      // If more than one page arrived, bridge to the previous snapshot.
      while (
        previous &&
        cursor &&
        !page.items.some(({ id }) => previous.has(id))
      ) {
        page = await api<Thread>(
          `${path}?before=${encodeURIComponent(cursor)}`,
          { signal },
        );
        pages.push(page.items);
        cursor = page.nextCursor;
      }

      if (signal.aborted) return;
      if (latest.items.length || !previous) {
        observed.current = new Set(latest.items.map(({ id }) => id));
      }
      const items = pages.reverse().flat();
      setThread((current) =>
        current
          ? {
              person: latest.person,
              items: mergeMessages(current.items, items),
              nextCursor: current.nextCursor,
            }
          : { ...latest, items },
      );
    },
    [path],
  );
  const { loading, error, refresh } = useVisibleRefresh(load);

  async function loadEarlier() {
    if (!thread?.nextCursor || loadingEarlier) return;
    setLoadingEarlier(true);
    setHistoryError("");
    try {
      const data = await api<Thread>(
        `${path}?before=${encodeURIComponent(thread.nextCursor)}`,
      );
      setThread(
        (current) =>
          current && {
            ...current,
            nextCursor: data.nextCursor,
            items: mergeMessages(current.items, data.items),
          },
      );
    } catch (failure) {
      setHistoryError(errorMessage(failure));
    } finally {
      setLoadingEarlier(false);
    }
  }

  return (
    <section className="messages-panel" aria-label="Cuộc trò chuyện">
      <div className="messages-heading">
        <button className="secondary-button" onClick={onCloseThread}>
          Về hộp thư
        </button>
        <button
          className="secondary-button"
          disabled={loading}
          onClick={refresh}
        >
          Làm mới tin nhắn
        </button>
      </div>
      {(error || historyError) && (
        <p role="alert" className="form-error">
          {error || historyError}
        </p>
      )}
      {loading && !thread && <p role="status">Đang tải tin nhắn…</p>}
      {thread && (
        <>
          <div className="thread-person">
            <Avatar user={thread.person} size="small" />
            <div>
              <h2>{thread.person.displayName}</h2>
              <small>@{thread.person.handle}</small>
            </div>
          </div>
          {thread.nextCursor && (
            <button
              className="secondary-button"
              disabled={loadingEarlier}
              onClick={() => void loadEarlier()}
            >
              Xem tin cũ hơn
            </button>
          )}
          {thread.items.length ? (
            <ol className="thread-list">
              {thread.items.map((message) => {
                const own = message.senderId === user.id;
                return (
                  <li
                    key={message.id}
                    className={own ? "message-own" : undefined}
                  >
                    <small>
                      {own ? "Bạn" : thread.person.displayName} ·{" "}
                      <time dateTime={message.createdAt}>
                        {postDate(message.createdAt)}
                      </time>
                    </small>
                    {message.body && <p>{message.body}</p>}
                    <MusicAttachment attachment={message} onPlay={onPlay} />
                  </li>
                );
              })}
            </ol>
          ) : (
            <p className="muted">
              Chưa có tin nhắn nào trong cuộc trò chuyện này.
            </p>
          )}
          <button className="primary-button" onClick={() => setComposing(true)}>
            <Icon name="chat" size={18} /> Soạn tin nhắn
          </button>
          {composing && (
            <Composer
              initial={{}}
              tracks={tracks}
              user={user}
              readOnly={false}
              onClose={() => {
                attempt.current = null;
                setComposing(false);
              }}
              onAuth={() => setComposing(false)}
              onPlay={onPlay}
              reply={{
                title: "Tin nhắn mới",
                audience: `Riêng tư · Gửi tới ${thread.person.displayName}`,
                bodyLabel: "Nội dung tin nhắn",
                submitLabel: "Gửi tin nhắn",
                submit: async (input) => {
                  attempt.current = messageAttempt(input, attempt.current);
                  let message: Message;
                  try {
                    message = await mutate<Message>(path, "POST", attempt.current);
                  } catch (failure) {
                    if (failure instanceof ApiError && failure.status < 500)
                      throw failure;
                    throw new Error(
                      "Chưa xác nhận được tin nhắn. Bấm gửi lại với nội dung và bài nhạc giữ nguyên để tránh gửi trùng.",
                    );
                  }
                  setThread(
                    (current) =>
                      current && {
                        ...current,
                        items: mergeMessages(current.items, [message]),
                      },
                  );
                },
              }}
            />
          )}
        </>
      )}
    </section>
  );
}
