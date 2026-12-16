import { ApiError, mutate } from "@/lib/api";

type Ticket = { url: string; token: string };

export function connectChatSocket(
  onReady: () => void,
  onChange: () => void,
  onDisconnect: () => void,
) {
  const request = new AbortController();
  let socket: WebSocket | undefined;
  let retry: ReturnType<typeof setTimeout> | undefined;
  let deadline: ReturnType<typeof setTimeout> | undefined;
  let heartbeat: ReturnType<typeof setInterval> | undefined;

  function clearConnectionTimers() {
    clearInterval(heartbeat);
    clearTimeout(deadline);
  }

  function retryLater() {
    onDisconnect();
    retry = setTimeout(() => void connect(), 10_000);
  }

  async function connect() {
    try {
      const ticket = await mutate<Ticket | undefined>(
        "/auth/chat-ticket",
        "POST",
        undefined,
        request.signal,
      );
      if (!ticket || request.signal.aborted) return;
      const connection = new WebSocket(ticket.url, [
        "song-social.v1",
        `ticket.${ticket.token}`,
      ]);
      socket = connection;
      deadline = setTimeout(() => connection.close(), 10_000);
      connection.onopen = () => {
        if (request.signal.aborted) return;
        heartbeat = setInterval(() => {
          if (connection.readyState !== WebSocket.OPEN) return;
          connection.send("ping");
          deadline = setTimeout(() => connection.close(), 10_000);
        }, 20_000);
      };
      connection.onmessage = ({ data }) => {
        if (request.signal.aborted) return;
        if (data === "ready") {
          clearTimeout(deadline);
          onReady();
        }
        if (data === "pong") clearTimeout(deadline);
        if (data === "messages.changed") onChange();
      };
      connection.onclose = () => {
        clearConnectionTimers();
        if (!request.signal.aborted && connection === socket) retryLater();
      };
    } catch (error) {
      if (
        !request.signal.aborted &&
        !(error instanceof ApiError && [401, 403, 404].includes(error.status))
      )
        retryLater();
    }
  }

  void connect();
  return () => {
    request.abort();
    clearConnectionTimers();
    clearTimeout(retry);
    socket?.close();
  };
}
