export interface User {
  id: string;
  handle: string;
  displayName: string;
  bio: string;
  avatarColor: string;
  followersCount: number;
  followingCount: number;
  following: boolean;
}
export interface Track {
  id: string;
  title: string;
  artist: string;
  youtubeId: string;
  genre: string;
  color: string;
}
export interface Passage {
  id: string;
  track: Track;
  text: string;
  language: string;
  startMs: number;
  endMs: number;
  verification: "REVIEWED";
  credit?: { text: string; url: string | null; licenseUrl: string | null } | null;
}
export interface Post {
  id: string;
  author: User;
  caption: string;
  track: Track;
  passage: Passage | null;
  createdAt: string;
  likesCount: number;
  commentsCount: number;
  liked: boolean;
  saved: boolean;
}
export interface MusicAttachment {
  track: Track | null;
  passage: Passage | null;
}
export interface ReplyInput {
  body: string;
  trackId?: string;
  passageId?: string;
}
export interface Comment extends MusicAttachment {
  id: string;
  author: User;
  body: string;
  createdAt: string;
}
export interface Message extends MusicAttachment {
  id: string;
  senderId: string;
  body: string;
  createdAt: string;
}
export interface Conversation {
  person: User;
  updatedAt: string;
}
export interface Page<T> {
  items: T[];
  nextCursor: string | null;
}
export interface PassageMatch {
  passage: Passage;
  matchType: "EXACT" | "PHRASE";
  score: number;
}
export type View = "feed" | "discover" | "library" | "messages" | "profile";

export interface PlaylistSummary {
  id: string;
  name: string;
}
export interface Playlist extends PlaylistSummary {
  tracks: Track[];
}
