import { Injectable } from '@angular/core';
import {
  AppSettings,
  CacheStats,
  Chapter,
  ChapterUpdate,
  DriveEntry,
  LibraryItem,
  MangaSearchResult,
  Page,
  ReadingProgress,
  SourceInfo,
} from '../models/ink.models';

declare global {
  interface Window {
    go?: {
      main?: {
        App?: Record<string, (...args: unknown[]) => Promise<unknown>>;
      };
    };
  }
}

@Injectable({ providedIn: 'root' })
export class WailsService {
  private call<T>(method: string, ...args: unknown[]): Promise<T> {
    const fn = window.go?.main?.App?.[method];
    if (!fn) {
      return Promise.reject(new Error(`Wails binding no disponible: ${method}`));
    }
    return fn(...args) as Promise<T>;
  }

  getSettings(): Promise<AppSettings> {
    return this.call<AppSettings>('GetSettings');
  }

  saveSettings(settings: AppSettings): Promise<AppSettings> {
    return this.call<AppSettings>('SaveSettings', settings);
  }

  pickAndAddLocalFolder(): Promise<LibraryItem[]> {
    return this.call<LibraryItem[]>('PickAndAddLocalFolder');
  }

  pickLocalFile(): Promise<LibraryItem | null> {
    return this.call<LibraryItem | null>('PickLocalFile');
  }

  scanLocalLibrary(): Promise<LibraryItem[]> {
    return this.call<LibraryItem[]>('ScanLocalLibrary');
  }

  getLibrary(): Promise<LibraryItem[]> {
    return this.call<LibraryItem[]>('GetLibrary');
  }

  addToLibrary(item: LibraryItem): Promise<void> {
    return this.call<void>('AddToLibrary', item);
  }

  removeFromLibrary(id: string): Promise<void> {
    return this.call<void>('RemoveFromLibrary', id);
  }

  getChapters(item: LibraryItem): Promise<Chapter[]> {
    return this.call<Chapter[]>('GetChapters', item);
  }

  getPages(chapter: Chapter): Promise<Page[]> {
    return this.call<Page[]>('GetPages', chapter);
  }

  saveProgress(progress: ReadingProgress): Promise<void> {
    return this.call<void>('SaveProgress', progress);
  }

  getChapterProgress(mangaId: string, chapterId: string): Promise<ReadingProgress | null> {
    return this.call<ReadingProgress | null>('GetChapterProgress', mangaId, chapterId);
  }

  getLatestProgressMap(): Promise<Record<string, ReadingProgress>> {
    return this.call<Record<string, ReadingProgress>>('GetLatestProgressMap');
  }

  listSources(): Promise<SourceInfo[]> {
    return this.call<SourceInfo[]>('ListSources');
  }

  searchSource(sourceId: string, query: string, page = 1): Promise<MangaSearchResult[]> {
    return this.call<MangaSearchResult[]>('SearchSource', sourceId, query, page);
  }

  addOPDSFeed(name: string, url: string, username: string, password: string): Promise<SourceInfo[]> {
    return this.call<SourceInfo[]>('AddOPDSFeed', name, url, username, password);
  }

  removeOPDSFeed(feedId: string): Promise<SourceInfo[]> {
    return this.call<SourceInfo[]>('RemoveOPDSFeed', feedId);
  }

  addCustomSource(name: string, baseUrl: string): Promise<SourceInfo[]> {
    return this.call<SourceInfo[]>('AddCustomSource', name, baseUrl);
  }

  removeCustomSource(sourceId: string): Promise<SourceInfo[]> {
    return this.call<SourceInfo[]>('RemoveCustomSource', sourceId);
  }

  openExternalURL(url: string): Promise<void> {
    return this.call<void>('OpenExternalURL', url);
  }

  importDriveCredentialsJSON(): Promise<AppSettings> {
    return this.call<AppSettings>('ImportDriveCredentialsJSON');
  }

  connectGoogleDrive(): Promise<void> {
    return this.call<void>('ConnectGoogleDrive');
  }

  disconnectGoogleDrive(): Promise<void> {
    return this.call<void>('DisconnectGoogleDrive');
  }

  listDriveFolder(folderId: string): Promise<DriveEntry[]> {
    return this.call<DriveEntry[]>('ListDriveFolder', folderId);
  }

  addDriveItemToLibrary(entry: DriveEntry): Promise<LibraryItem[]> {
    return this.call<LibraryItem[]>('AddDriveItemToLibrary', entry);
  }

  importDriveFolderToLibrary(folderId: string): Promise<LibraryItem[]> {
    return this.call<LibraryItem[]>('ImportDriveFolderToLibrary', folderId);
  }

  cacheDriveFile(fileId: string, format: string): Promise<string> {
    return this.call<string>('CacheDriveFile', fileId, format);
  }

  getCacheStats(): Promise<CacheStats> {
    return this.call<CacheStats>('GetCacheStats');
  }

  clearCache(): Promise<void> {
    return this.call<void>('ClearCache');
  }

  getChapterUpdates(): Promise<Record<string, ChapterUpdate>> {
    return this.call<Record<string, ChapterUpdate>>('GetChapterUpdates');
  }

  checkForNewChapters(): Promise<ChapterUpdate[]> {
    return this.call<ChapterUpdate[]>('CheckForNewChapters');
  }

  markMangaSeen(mangaId: string): Promise<void> {
    return this.call<void>('MarkMangaSeen', mangaId);
  }
}
