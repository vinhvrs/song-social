import assert from "node:assert/strict";
import test from "node:test";
import { messageAttempt } from "../src/lib/message-attempt.ts";

test("only a retry of the same open draft reuses its message ID", () => {
  const draft = { body: "Chào bạn", trackId: "song", passageId: "line" };
  const first = messageAttempt(draft, null);
  assert.match(first.clientMessageId, /^[a-f0-9-]{36}$/);
  assert.deepEqual(messageAttempt({ ...draft }, first), first);
  for (const edit of [
    { body: "Xin chào" },
    { trackId: "other" },
    { passageId: "other" },
    { passageId: undefined },
  ]) {
    assert.notEqual(
      messageAttempt({ ...draft, ...edit }, first).clientMessageId,
      first.clientMessageId,
    );
  }
  assert.notEqual(messageAttempt(draft, null).clientMessageId, first.clientMessageId);
});
