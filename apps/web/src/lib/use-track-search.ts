import { useEffect, useState } from "react";
import { api, errorMessage } from "@/lib/api";
import type { Track } from "@/lib/types";

export function useTrackSearch(
  initial: Track[],
  query: string,
  genre: string,
  live: boolean,
) {
  const text = query.trim();
  const path =
    text || genre ? `/tracks?${new URLSearchParams({ q: text, genre })}` : "";
  const [result, setResult] = useState<{
    path: string;
    items: Track[];
    error: string;
  } | null>(null);

  useEffect(() => {
    if (!live || !path) return;
    const controller = new AbortController();
    const timer = setTimeout(() => {
      api<{ items: Track[] }>(path, { signal: controller.signal })
        .then(({ items }) => {
          if (!controller.signal.aborted) setResult({ path, items, error: "" });
        })
        .catch((error) => {
          if (!controller.signal.aborted)
            setResult({ path, items: [], error: errorMessage(error) });
        });
    }, 250);
    return () => {
      clearTimeout(timer);
      controller.abort();
    };
  }, [live, path]);

  if (!path) return { items: initial, loading: false, error: "" };
  if (!live) {
    const needle = text.toLocaleLowerCase("vi");
    return {
      items: initial.filter(
        (track) =>
          (!genre || track.genre === genre) &&
          [track.title, track.artist].some((name) =>
            name.toLocaleLowerCase("vi").includes(needle),
          ),
      ),
      loading: false,
      error: "",
    };
  }
  if (result?.path !== path) return { items: [], loading: true, error: "" };
  return { items: result.items, loading: false, error: result.error };
}
