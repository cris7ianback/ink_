export type ReadingMode = 'webtoon' | 'rtl' | 'ltr';
export type ZoomMode = 'fit-width' | 'fit-height' | 'original';
export type ThemeMode = 'dark' | 'amoled' | 'light' | 'sepia';

export interface LibraryItem {
  id: string;
  title: string;
  sourceType: 'local' | 'gdrive' | 'mangadex' | 'opds' | string;
  sourceId: string;
  pathOrId: string;
  format: 'folder' | 'cbz' | 'zip' | 'pdf' | 'remote' | string;
  coverUrl: string;
  description: string;
  author: string;
  addedAt: number;
  lastReadAt: number;
}

export interface Chapter {
  id: string;
  mangaId: string;
  title: string;
  number: number;
  volume: string;
  language: string;
  sourceType: string;
  sourceId: string;
  pathOrId: string;
  format: string;
  pageCount: number;
  isOffline: boolean;
}

export interface Page {
  index: number;
  url: string;
  format: 'image' | 'pdf' | string;
  name: string;
}

export interface ReadingProgress {
  mangaId: string;
  chapterId: string;
  chapterTitle: string;
  pageIndex: number;
  totalPages: number;
  scrollPercent: number;
  readingMode: ReadingMode;
  zoomMode: ZoomMode;
  updatedAt: number;
  chapterIndex?: number;
  totalChapters?: number;
}

export interface OPDSFeed {
  id: string;
  name: string;
  url: string;
  username: string;
  password: string;
}

export interface CustomSource {
  id: string;
  name: string;
  baseUrl: string;
}

export interface AppSettings {
  theme: ThemeMode;
  defaultReadingMode: ReadingMode;
  defaultZoomMode: ZoomMode;
  localFolders: string[];
  gdriveClientId: string;
  gdriveClientSecret: string;
  gdriveConnected: boolean;
  gdriveRootFolderId?: string;
  gdriveRootFolderName?: string;
  mangadexLanguages: string[];
  opdsFeeds: OPDSFeed[];
  customSources?: CustomSource[];
}

export interface DriveEntry {
  id: string;
  name: string;
  mimeType: string;
  isFolder: boolean;
  size: number;
  modifiedTime: string;
  format: string;
  isCached: boolean;
  thumbnailUrl?: string;
}

export interface SourceInfo {
  id: string;
  name: string;
  type: string;
  description: string;
  baseUrl: string;
}

export interface MangaSearchResult {
  id: string;
  sourceId: string;
  sourceType: string;
  title: string;
  description: string;
  coverUrl: string;
  author: string;
  status: string;
  tags: string[];
}

export interface CacheStats {
  totalFiles: number;
  totalBytes: number;
  cacheDir: string;
}

export interface ChapterUpdate {
  mangaId: string;
  mangaTitle: string;
  knownCount: number;
  newCount: number;
  latestChapter: string;
  checkedAt: number;
}
