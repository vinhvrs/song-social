import { PassageCredit } from "./passage-credit";
import type {
  MusicAttachment as Attachment,
  Passage,
  Track,
} from "@/lib/types";
import { formatTime, Icon } from "./ui";

export function MusicAttachment({
  attachment: { track, passage },
  onPlay,
}: {
  attachment: Attachment;
  onPlay: (track: Track, passage?: Passage | null) => void;
}) {
  if (!track) return null;
  return (
    <>
      <button className="music-attachment" onClick={() => onPlay(track, passage)}>
        <Icon name="play" size={18} />
        <span>
          <strong>{track.title}</strong>
          <small>
            {track.artist}
            {passage &&
              ` · ${formatTime(passage.startMs)}–${formatTime(passage.endMs)}`}
          </small>
          {passage && <span>“{passage.text}”</span>}
        </span>
      </button>
      <PassageCredit passage={passage} />
    </>
  );
}
