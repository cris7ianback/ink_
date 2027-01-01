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
import { WebBackendService } from './web-backend.service';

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
  constructor(private web: WebBackendService) {}

  get isDesktop(): boolean {
    return !!window.go?.main?.App;
  }

  private call<T>(method: string, ...args: unknown[]): Promise<T> {
    const fn = window.go?.main?.App?.[method];
    if (!fn) {
      return Promise.reject(new Error(`Wails binding no disponible: ${method}`));
    }
    return fn(...args) as Promise<T>;
  }

  getSettings(): Promise<AppSettings> {
    return this.isDesktop ? this.call<AppSettings>('GetSettings') : this.web.getSettings();
  }

  saveSettings(settings: AppSettings): Promise<AppSettings> {
    return this.isDesktop ? this.call<AppSettings>('SaveSettings', settings) : this.web.saveSettings(settings);
  }

  pickAndAddLocalFolder(): Promise<LibraryItem[]> {
    return this.isDesktop ? this.call<LibraryItem[]>('PickAndAddLocalFolder') : this.web.pickAndAddLocalFolder();
  }

  pickLocalFile(): Promise<LibraryItem | null> {
    return this.isDesktop ? this.call<LibraryItem | null>('PickLocalFile') : this.web.pickLocalFile();
  }

  scanLocalLibrary(): Promise<LibraryItem[]> {
    return this.isDesktop ? this.call<LibraryItem[]>('ScanLocalLibrary') : this.web.scanLocalLibrary();
  }

  getLibrary(): Promise<LibraryItem[]> {
    return this.isDesktop ? this.call<LibraryItem[]>('GetLibrary') : this.web.getLibrary();
  }

  addToLibrary(item: LibraryItem): Promise<void> {
    return this.isDesktop ? this.call<void>('AddToLibrary', item) : this.web.addToLibrary(item);
  }

  removeFromLibrary(id: string): Promise<void> {
    return this.isDesktop ? this.call<void>('RemoveFromLibrary', id) : this.web.removeFromLibrary(id);
  }

  getChapters(item: LibraryItem): Promise<Chapter[]> {
    return this.isDesktop ? this.call<Chapter[]>('GetChapters', item) : this.web.getChapters(item);
  }

  getPages(chapter: Chapter): Promise<Page[]> {
    return this.isDesktop ? this.call<Page[]>('GetPages', chapter) : this.web.getPages(chapter);
  }

  saveProgress(progress: ReadingProgress): Promise<void> {
    return this.isDesktop ? this.call<void>('SaveProgress', progress) : this.web.saveProgress(progress);
  }

  getChapterProgress(mangaId: string, chapterId: string): Promise<ReadingProgress | null> {
    return this.isDesktop
      ? this.call<ReadingProgress | null>('GetChapterProgress', mangaId, chapterId)
      : this.web.getChapterProgress(mangaId, chapterId);
  }

  getLatestProgressMap(): Promise<Record<string, ReadingProgress>> {
    return this.isDesktop ? this.call<Record<string, ReadingProgress>>('GetLatestProgressMap') : this.web.getLatestProgressMap();
  }

  listSources(): Promise<SourceInfo[]> {
    return this.isDesktop ? this.call<SourceInfo[]>('ListSources') : this.web.listSources();
  }

  searchSource(sourceId: string, query: string, page = 1): Promise<MangaSearchResult[]> {
    return this.isDesktop
      ? this.call<MangaSearchResult[]>('SearchSource', sourceId, query, page)
      : this.web.searchSource(sourceId, query, page);
  }

  addOPDSFeed(name: string, url: string, username: string, password: string): Promise<SourceInfo[]> {
    return this.isDesktop
      ? this.call<SourceInfo[]>('AddOPDSFeed', name, url, username, password)
      : this.web.addOPDSFeed(name, url, username, password);
  }

  removeOPDSFeed(feedId: string): Promise<SourceInfo[]> {
    return this.isDesktop ? this.call<SourceInfo[]>('RemoveOPDSFeed', feedId) : this.web.removeOPDSFeed(feedId);
  }

  addCustomSource(name: string, baseUrl: string): Promise<SourceInfo[]> {
    return this.isDesktop
      ? this.call<SourceInfo[]>('AddCustomSource', name, baseUrl)
      : this.web.addCustomSource(name, baseUrl);
  }

  removeCustomSource(sourceId: string): Promise<SourceInfo[]> {
    return this.isDesktop
      ? this.call<SourceInfo[]>('RemoveCustomSource', sourceId)
      : this.web.removeCustomSource(sourceId);
  }

  openExternalURL(url: string): Promise<void> {
    if (!this.isDesktop) {
      window.open(url, '_blank', 'noopener');
      return Promise.resolve();
    }
    return this.call<void>('OpenExternalURL', url);
  }

  importDriveCredentialsJSON(): Promise<AppSettings> {
    return this.isDesktop ? this.call<AppSettings>('ImportDriveCredentialsJSON') : this.web.getSettings();
  }

  connectGoogleDrive(): Promise<void> {
    return this.isDesktop ? this.call<void>('ConnectGoogleDrive') : this.web.connectGoogleDrive();
  }

  openGoogleDrivePicker(): Promise<DriveEntry[]> {
    return this.isDesktop ? Promise.resolve([]) : this.web.openGoogleDrivePicker();
  }

  disconnectGoogleDrive(): Promise<void> {
    return this.isDesktop ? this.call<void>('DisconnectGoogleDrive') : this.web.disconnectGoogleDrive();
  }

  listDriveFolder(folderId: string): Promise<DriveEntry[]> {
    return this.isDesktop ? this.call<DriveEntry[]>('ListDriveFolder', folderId) : this.web.listDriveFolder(folderId);
  }

  addDriveItemToLibrary(entry: DriveEntry): Promise<LibraryItem[]> {
    return this.isDesktop ? this.call<LibraryItem[]>('AddDriveItemToLibrary', entry) : this.web.addDriveItemToLibrary(entry);
  }

  importDriveFolderToLibrary(folderId: string): Promise<LibraryItem[]> {
    return this.isDesktop
      ? this.call<LibraryItem[]>('ImportDriveFolderToLibrary', folderId)
      : this.web.importDriveFolderToLibrary(folderId);
  }

  cacheDriveFile(fileId: string, format: string): Promise<string> {
    return this.isDesktop ? this.call<string>('CacheDriveFile', fileId, format) : this.web.cacheDriveFile(fileId);
  }

  readDriveSyncJSON(): Promise<string> {
    return this.isDesktop ? this.call<string>('ReadDriveSyncJSON') : this.web.readDriveSyncJSON();
  }

  writeDriveSyncJSON(payload: string): Promise<void> {
    return this.isDesktop ? this.call<void>('WriteDriveSyncJSON', payload) : this.web.writeDriveSyncJSON(payload);
  }

  getCacheStats(): Promise<CacheStats> {
    return this.isDesktop ? this.call<CacheStats>('GetCacheStats') : this.web.getCacheStats();
  }

  clearCache(): Promise<void> {
    return this.isDesktop ? this.call<void>('ClearCache') : this.web.clearCache();
  }

  getChapterUpdates(): Promise<Record<string, ChapterUpdate>> {
    return this.isDesktop ? this.call<Record<string, ChapterUpdate>>('GetChapterUpdates') : this.web.getChapterUpdates();
  }

  checkForNewChapters(): Promise<ChapterUpdate[]> {
    return this.isDesktop ? this.call<ChapterUpdate[]>('CheckForNewChapters') : this.web.checkForNewChapters();
  }

  markMangaSeen(mangaId: string): Promise<void> {
    if (!this.isDesktop) return Promise.resolve();
    return this.call<void>('MarkMangaSeen', mangaId);
  }
}
