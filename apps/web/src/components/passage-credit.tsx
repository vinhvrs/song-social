import type { Passage } from "@/lib/types";

export function PassageCredit({ passage }: { passage?: Passage | null }) {
  const credit = passage?.credit;
  if (!credit) return null;

  return (
    <div className="passage-credit">
      <span>Ghi công lời hát: {credit.text}</span>
      {credit.url && (
        <a href={credit.url} target="_blank" rel="noopener noreferrer">
          Nguồn ghi công
        </a>
      )}
      {credit.licenseUrl && (
        <a href={credit.licenseUrl} target="_blank" rel="noopener noreferrer">
          Giấy phép
        </a>
      )}
    </div>
  );
}
