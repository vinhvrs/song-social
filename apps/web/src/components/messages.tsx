"use client";
import { useEffect, useState } from "react";
import { api, errorMessage, mutate } from "@/lib/api";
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
      key={handle}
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
  const [error, setError] = useState("");
  const [version, setVersion] = useState(0);
  useEffect(() => {
    const controller = new AbortController();
    api<{ items: Conversation[] }>("/messages", { signal: controller.signal })
      .then(({ items }) => {
        if (!controller.signal.aborted) setConversations(items);
      })
      .catch((error) => {
        if (!controller.signal.aborted) setError(errorMessage(error));
      });
    return () => controller.abort();
  }, [version]);

  return (
    <section className="messages-panel" aria-label="Hộp thư">
      <div className="messages-heading">
        <h2>Hộp thư</h2>
        <button
          className="secondary-button"
          onClick={() => {
            setError("");
            setVersion((current) => current + 1);
          }}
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
  const [error, setError] = useState("");
  const [loading, setLoading] = useState(true);
  const [version, setVersion] = useState(0);
  const [composing, setComposing] = useState(false);
  const path = `/messages/${encodeURIComponent(handle)}`;
  useEffect(() => {
    const controller = new AbortController();
    api<Thread>(path, { signal: controller.signal })
      .then((data) => {
        if (!controller.signal.aborted) setThread(data);
      })
      .catch((error) => {
        if (!controller.signal.aborted) setError(errorMessage(error));
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [path, version]);

  async function loadEarlier() {
    if (!thread?.nextCursor || loading) return;
    setLoading(true);
    setError("");
    try {
      const data = await api<Thread>(
        `${path}?before=${encodeURIComponent(thread.nextCursor)}`,
      );
      setThread(
        (current) =>
          current && {
            ...current,
            nextCursor: data.nextCursor,
            items: [...data.items, ...current.items],
          },
      );
    } catch (error) {
      setError(errorMessage(error));
    } finally {
      setLoading(false);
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
          onClick={() => {
            setLoading(true);
            setError("");
            setVersion((current) => current + 1);
          }}
        >
          Làm mới tin nhắn
        </button>
      </div>
      {error && (
        <p role="alert" className="form-error">
          {error}
        </p>
      )}
      {loading && <p role="status">Đang tải tin nhắn…</p>}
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
              disabled={loading}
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
          <button
            className="primary-button"
            disabled={loading}
            onClick={() => setComposing(true)}
          >
            <Icon name="chat" size={18} /> Soạn tin nhắn
          </button>
          {composing && (
            <Composer
              initial={{}}
              tracks={tracks}
              user={user}
              readOnly={false}
              onClose={() => setComposing(false)}
              onAuth={() => setComposing(false)}
              onPlay={onPlay}
              reply={{
                title: "Tin nhắn mới",
                audience: `Riêng tư · Gửi tới ${thread.person.displayName}`,
                bodyLabel: "Nội dung tin nhắn",
                submitLabel: "Gửi tin nhắn",
                submit: async (input) => {
                  const message = await mutate<Message>(path, "POST", input);
                  setThread(
                    (current) =>
                      current && {
                        ...current,
                        items: [...current.items, message],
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
