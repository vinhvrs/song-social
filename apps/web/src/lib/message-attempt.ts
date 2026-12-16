import type { ReplyInput } from "./types";

export type MessageAttempt = ReplyInput & { clientMessageId: string };

// Scope the last attempt to one open composer, never to the account or device.
export function messageAttempt(
  input: ReplyInput,
  previous: MessageAttempt | null,
): MessageAttempt {
  if (
    previous &&
    previous.body === input.body &&
    previous.trackId === input.trackId &&
    previous.passageId === input.passageId
  ) {
    return previous;
  }
  return { ...input, clientMessageId: crypto.randomUUID() };
}
