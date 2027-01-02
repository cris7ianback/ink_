import { Injectable } from '@angular/core';
import JSZip from 'jszip';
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

const DB_NAME = 'ink_web_db';
const DB_VERSION = 1;
const STORE_BLOBS = 'blobs';
const KEY_SETTINGS = 'ink_web_settings_v1';
const KEY_LIBRARY = 'ink_web_library_v1';
const KEY_PROGRESS = 'ink_web_progress_v1';
const KEY_GDRIVE_TOKEN = 'ink_web_gdrive_token';

const DESKTOP_CLIENT_ID = '276262269814-vegk01gt2kj7njrhci76rbgpi7gh8595.apps.googleusercontent.com';
const DEFAULT_WEB_CLIENT_ID = '276262269814-tpg7jnt2crg984sd0c0nj61jmgaf78p7.apps.googleusercontent.com';
const SOURCE_PROXY_URL = 'https://vbtgedixzoxatxzolhfw.supabase.co/functions/v1/ink-source-proxy';
const GDRIVE_AUTH_URL = 'https://vbtgedixzoxatxzolhfw.supabase.co/functions/v1/ink-gdrive-auth';
const IMAGE_EXTS = new Set(['jpg', 'jpeg', 'png', 'webp', 'gif', 'avif', 'bmp']);

function isImageName(name: string): boolean {
  const ext = name.split('.').pop()?.toLowerCase() ?? '';
  return IMAGE_EXTS.has(ext);
}

function naturalCompare(a: string, b: string): number {
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
}

@Injectable({ providedIn: 'root' })
export class WebBackendService {
  private dbPromise: Promise<IDBDatabase> | null = null;
  private driveChapterCache = new Map<string, Chapter[]>();
  private authReady: Promise<void>;

  constructor() {
    this.captureOAuthHashToken();
    this.authReady = this.captureOAuthCode();
  }

  private async captureOAuthCode(): Promise<void> {
    try {
      const params = new URLSearchParams(window.location.search);
      const code = params.get('code');
      if (!code) return;
      const redirectUri = new URL('./', document.baseURI).href;
      // Clean ?code= from URL immediately so reload doesn't re-submit it
      history.replaceState(null, '', window.location.pathname + window.location.hash);

      const resp = await fetch(GDRIVE_AUTH_URL, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: 'exchange', code, redirectUri }),
      });
      const data = await resp.json().catch(() => ({}));
      if (resp.ok && data.access_token) {
        const prev = this.loadStoredDriveToken();
        const expiresIn = Number(data.expires_in ?? 3600);
        localStorage.setItem(
          KEY_GDRIVE_TOKEN,
          JSON.stringify({
            accessToken: data.access_token,
            refreshToken: data.refresh_token || prev?.refreshToken || '',
            expiresAt: Date.now() + Math.max(60, expiresIn - 60) * 1000,
          }),
        );
      }
    } catch {
      // ignore
    }
  }

  private captureOAuthHashToken(): void {
    try {
      const hash = window.location.hash;
      if (!hash || !hash.includes('access_token=')) return;
      if (hash.includes('type=recovery') || hash.includes('type=signup') || hash.includes('type=magiclink')) return;
      const params = new URLSearchParams(hash.substring(1));
      const token = params.get('access_token');
      const expiresIn = Number(params.get('expires_in') ?? '3600');
      if (token) {
        localStorage.setItem(
          KEY_GDRIVE_TOKEN,
          JSON.stringify({ accessToken: token, expiresAt: Date.now() + (expiresIn - 60) * 1000 }),
        );
        history.replaceState(null, '', window.location.pathname + window.location.search);
      }
    } catch {
      // ignore
    }
  }

  private openIDB(): Promise<IDBDatabase> {
    if (!this.dbPromise) {
      this.dbPromise = new Promise((resolve, reject) => {
        const req = indexedDB.open(DB_NAME, DB_VERSION);
        req.onupgradeneeded = () => {
          const db = req.result;
          if (!db.objectStoreNames.contains(STORE_BLOBS)) {
            db.createObjectStore(STORE_BLOBS);
          }
        };
        req.onsuccess = () => resolve(req.result);
        req.onerror = () => reject(req.error);
      });
    }
    return this.dbPromise;
  }

  private async putBuffer(key: string, buffer: ArrayBuffer, type = 'application/octet-stream'): Promise<void> {
    // Skip IndexedDB caching for very large volumes (>45 MB) to avoid iOS Safari quota/IO failures
    if (buffer.byteLength > 45 * 1024 * 1024) return;
    try {
      const db = await this.openIDB();
      await new Promise<void>((resolve, reject) => {
        const tx = db.transaction(STORE_BLOBS, 'readwrite');
        tx.objectStore(STORE_BLOBS).put({ buffer, type }, key);
        tx.oncomplete = () => resolve();
        tx.onerror = () => reject(tx.error);
      });
    } catch {
      // Best-effort offline cache: never block reading if iOS Safari rejects IndexedDB write
    }
  }

  private async putBlob(key: string, blob: Blob): Promise<void> {
    try {
      const buffer = await blob.arrayBuffer();
      await this.putBuffer(key, buffer, blob.type || 'application/octet-stream');
    } catch {
      // ignore
    }
  }

  private async deleteBlob(key: string): Promise<void> {
    try {
      const db = await this.openIDB();
      await new Promise<void>((resolve) => {
        const tx = db.transaction(STORE_BLOBS, 'readwrite');
        tx.objectStore(STORE_BLOBS).delete(key);
        tx.oncomplete = () => resolve();
        tx.onerror = () => resolve();
      });
    } catch {
      // ignore
    }
  }

  private async getBuffer(key: string): Promise<{ buffer: ArrayBuffer; type: string } | null> {
    try {
      const db = await this.openIDB();
      const raw = await new Promise<unknown>((resolve, reject) => {
        const tx = db.transaction(STORE_BLOBS, 'readonly');
        const req = tx.objectStore(STORE_BLOBS).get(key);
        req.onsuccess = () => resolve(req.result ?? null);
        req.onerror = () => reject(req.error);
      });
      if (!raw) return null;
      if (raw instanceof Blob) {
        try {
          const buffer = await raw.arrayBuffer();
          return { buffer, type: raw.type || 'application/octet-stream' };
        } catch {
          await this.deleteBlob(key);
          return null;
        }
      }
      const rec = raw as { buffer?: ArrayBuffer; type?: string };
      if (rec?.buffer instanceof ArrayBuffer) {
        return { buffer: rec.buffer, type: rec.type || 'application/octet-stream' };
      }
      return null;
    } catch {
      await this.deleteBlob(key);
      return null;
    }
  }

  private async getBlob(key: string): Promise<Blob | null> {
    const rec = await this.getBuffer(key);
    return rec ? new Blob([rec.buffer], { type: rec.type }) : null;
  }

  private async listBlobKeys(): Promise<string[]> {
    const db = await this.openIDB();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(STORE_BLOBS, 'readonly');
      const req = tx.objectStore(STORE_BLOBS).getAllKeys();
      req.onsuccess = () => resolve((req.result as string[]) ?? []);
      req.onerror = () => reject(req.error);
    });
  }

  private async clearBlobs(): Promise<void> {
    const db = await this.openIDB();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(STORE_BLOBS, 'readwrite');
      tx.objectStore(STORE_BLOBS).clear();
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error);
    });
  }

  // ---------- Settings ----------

  async getSettings(): Promise<AppSettings> {
    await this.authReady;
    const def: AppSettings = {
      theme: 'dark',
      defaultReadingMode: 'webtoon',
      defaultZoomMode: 'fit-width',
      localFolders: [],
      gdriveClientId: DEFAULT_WEB_CLIENT_ID,
      gdriveClientSecret: '',
      gdriveConnected: this.isDriveConnected(),
      mangadexLanguages: ['es', 'es-la', 'en'],
      opdsFeeds: [],
      customSources: [],
    };
    try {
      const raw = localStorage.getItem(KEY_SETTINGS);
      if (!raw) return def;
      const parsed = JSON.parse(raw) as Partial<AppSettings>;
      return {
        ...def,
        ...parsed,
        gdriveConnected: this.isDriveConnected(),
        localFolders: parsed.localFolders ?? [],
        opdsFeeds: parsed.opdsFeeds ?? [],
        customSources: parsed.customSources ?? [],
      };
    } catch {
      return def;
    }
  }

  async saveSettings(settings: AppSettings): Promise<AppSettings> {
    localStorage.setItem(KEY_SETTINGS, JSON.stringify(settings));
    return { ...settings, gdriveConnected: this.isDriveConnected() };
  }

  // ---------- Library ----------

  async getLibrary(): Promise<LibraryItem[]> {
    try {
      const raw = localStorage.getItem(KEY_LIBRARY);
      const list = raw ? (JSON.parse(raw) as LibraryItem[]) : [];
      return list.sort((a, b) => (b.lastReadAt || b.addedAt) - (a.lastReadAt || a.addedAt));
    } catch {
      return [];
    }
  }

  private saveLibrary(items: LibraryItem[]): void {
    localStorage.setItem(KEY_LIBRARY, JSON.stringify(items));
  }

  async addToLibrary(item: LibraryItem): Promise<void> {
    const list = await this.getLibrary();
    const idx = list.findIndex((i) => i.id === item.id);
    if (idx >= 0) {
      list[idx] = { ...list[idx], ...item, coverUrl: item.coverUrl || list[idx].coverUrl };
    } else {
      list.unshift(item);
    }
    this.saveLibrary(list);
  }

  async removeFromLibrary(id: string): Promise<void> {
    const list = (await this.getLibrary()).filter((i) => i.id !== id);
    this.saveLibrary(list);
  }

  private pickFilesFromBrowser(accept: string, multiple: boolean): Promise<File[]> {
    return new Promise((resolve) => {
      const input = document.createElement('input');
      input.type = 'file';
      input.accept = accept;
      input.multiple = multiple;
      input.onchange = () => resolve(Array.from(input.files ?? []));
      input.click();
    });
  }

  async pickAndAddLocalFolder(): Promise<LibraryItem[]> {
    const files = await this.pickFilesFromBrowser('.cbz,.zip,.pdf,image/*', true);
    if (files.length === 0) return this.getLibrary();

    const archives = files.filter((f) => /\.(cbz|zip|pdf)$/i.test(f.name));
    const images = files.filter((f) => isImageName(f.name));

    for (const file of archives) {
      await this.importArchiveFile(file);
    }

    if (images.length > 0) {
      images.sort((a, b) => naturalCompare(a.name, b.name));
      const id = `local_imgs_${Date.now()}`;
      const keys: string[] = [];
      for (let i = 0; i < images.length; i++) {
        const k = `${id}_p_${i}`;
        await this.putBlob(k, images[i]);
        keys.push(k);
      }
      localStorage.setItem(`ink_web_imgset_${id}`, JSON.stringify(keys));
      const coverUrl = URL.createObjectURL(images[0]);
      await this.addToLibrary({
        id,
        title: `Imágenes (${images.length} págs)`,
        sourceType: 'local',
        sourceId: 'local',
        pathOrId: id,
        format: 'folder',
        coverUrl,
        description: '',
        author: '',
        addedAt: Math.floor(Date.now() / 1000),
        lastReadAt: 0,
      });
    }
    return this.getLibrary();
  }

  async pickLocalFile(): Promise<LibraryItem | null> {
    const files = await this.pickFilesFromBrowser('.cbz,.zip,.pdf', false);
    if (files.length === 0) return null;
    return this.importArchiveFile(files[0]);
  }

  private async importArchiveFile(file: File): Promise<LibraryItem> {
    const ext = file.name.split('.').pop()?.toLowerCase() ?? 'cbz';
    const format = ext === 'pdf' ? 'pdf' : ext === 'zip' ? 'zip' : 'cbz';
    const id = `local_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    await this.putBlob(id, file);

    const title = file.name.replace(/\.(cbz|zip|pdf)$/i, '');
    let coverUrl = '';
    if (format === 'cbz' || format === 'zip') {
      try {
        const zip = await JSZip.loadAsync(file);
        const imgs = Object.keys(zip.files)
          .filter((k) => !zip.files[k].dir && !k.includes('__MACOSX') && isImageName(k))
          .sort(naturalCompare);
        if (imgs.length > 0) {
          const blob = await zip.files[imgs[0]].async('blob');
          coverUrl = await this.blobToDataUrl(blob);
        }
      } catch {
        // ignore cover error
      }
    } else {
      coverUrl = await this.fetchAniListCover(title);
    }

    const item: LibraryItem = {
      id,
      title,
      sourceType: 'local',
      sourceId: 'local',
      pathOrId: id,
      format,
      coverUrl,
      description: '',
      author: '',
      addedAt: Math.floor(Date.now() / 1000),
      lastReadAt: 0,
    };
    await this.addToLibrary(item);
    return item;
  }

  private blobToDataUrl(blob: Blob): Promise<string> {
    return new Promise((resolve) => {
      const reader = new FileReader();
      reader.onloadend = () => resolve(typeof reader.result === 'string' ? reader.result : '');
      reader.onerror = () => resolve('');
      reader.readAsDataURL(blob);
    });
  }

  async scanLocalLibrary(): Promise<LibraryItem[]> {
    const settings = await this.getSettings();
    if (this.isDriveConnected() && settings.gdriveRootFolderId && settings.gdriveRootFolderId !== 'root') {
      try {
        this.emitImportProgress(`Sincronizando carpeta "${settings.gdriveRootFolderName || 'Drive'}"...`, 12, false);
        const entries = await this.listDriveFolder(settings.gdriveRootFolderId);
        const valid = entries.filter((e) => e.isFolder || e.format === 'cbz' || e.format === 'zip' || e.format === 'pdf');
        const existingIds = new Set((await this.getLibrary()).map((i) => i.id));
        const newEntries = valid.filter((e) => !existingIds.has(`gdrive_${e.id}`));
        for (let i = 0; i < newEntries.length; i++) {
          const e = newEntries[i];
          const pct = 15 + ((i + 1) / Math.max(1, newEntries.length)) * 45;
          this.emitImportProgress(`Sincronizando nuevos (${i + 1}/${newEntries.length}): ${e.name}`, pct, false);
          await this.addDriveItemToLibrary(e);
        }
      } catch {
        // ignore
      }
    }
    const items = await this.getLibrary();
    const missing = items.filter((it) => it.sourceType === 'gdrive' && !it.coverUrl);
    for (let i = 0; i < missing.length; i++) {
      const it = missing[i];
      const pct = 60 + ((i + 1) / Math.max(1, missing.length)) * 38;
      this.emitImportProgress(`Portadas HD (${i + 1}/${missing.length}): ${it.title}`, pct, false);
      const cover = await this.fetchAniListCover(it.title);
      if (cover) {
        it.coverUrl = cover;
        await this.addToLibrary(it);
        window.dispatchEvent(new CustomEvent('ink:library-updated'));
      }
    }
    this.emitImportProgress('✓ Carpetas sincronizadas · Todo al día', 100, true);
    return this.getLibrary();
  }

  // ---------- Chapters & Pages ----------

  async getChapters(item: LibraryItem): Promise<Chapter[]> {
    if (item.sourceType === 'local') {
      return [
        {
          id: item.pathOrId,
          mangaId: item.id,
          title: item.title,
          number: 1,
          volume: '',
          language: '',
          sourceType: 'local',
          sourceId: 'local',
          pathOrId: item.pathOrId,
          format: item.format,
          pageCount: 0,
          isOffline: true,
        },
      ];
    }

    if (item.sourceType === 'gdrive') {
      if (item.format !== 'folder') {
        const cached = !!(await this.getBlob(`gdrive_${item.pathOrId}`));
        return [
          {
            id: item.pathOrId,
            mangaId: item.id,
            title: item.title,
            number: 1,
            volume: '',
            language: '',
            sourceType: 'gdrive',
            sourceId: 'gdrive',
            pathOrId: item.pathOrId,
            format: item.format,
            pageCount: 0,
            isOffline: cached,
          },
        ];
      }
      const cachedList = this.driveChapterCache.get(item.pathOrId);
      if (cachedList) return cachedList;
      const chs = await this.collectDriveChapters(item.id, item.pathOrId, '', 0);
      this.driveChapterCache.set(item.pathOrId, chs);
      return chs;
    }

    if (item.sourceId === 'mangadex') {
      return this.getMangaDexChapters(item.pathOrId);
    }

    if (item.sourceId.startsWith('web_')) {
      const s = await this.getSettings();
      const cs = (s.customSources ?? []).find((c) => `web_${c.id}` === item.sourceId);
      if (!cs) return [];
      const params = new URLSearchParams({
        action: 'chapters',
        baseUrl: cs.baseUrl,
        path: item.pathOrId,
      });
      const resp = await fetch(`${SOURCE_PROXY_URL}?${params.toString()}`);
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) throw new Error(data.error || `HTTP ${resp.status}`);
      return (data.chapters ?? []).map((c: any, idx: number) => ({
        id: String(c.id),
        mangaId: item.id,
        title: String(c.title || `Capítulo ${idx + 1}`),
        number: Number(c.number ?? idx + 1),
        volume: '',
        language: 'es',
        sourceType: 'custom',
        sourceId: item.sourceId,
        pathOrId: String(c.id),
        format: 'remote',
        pageCount: 0,
        isOffline: false,
      }));
    }

    return [];
  }

  private async collectDriveChapters(
    mangaId: string,
    folderId: string,
    prefix: string,
    depth: number,
  ): Promise<Chapter[]> {
    const entries = await this.listDriveFolder(folderId);
    const chapters: Chapter[] = [];
    const subfolders: DriveEntry[] = [];
    let imgCount = 0;

    for (const e of entries) {
      if (e.format === 'image') {
        imgCount++;
      } else if (
        e.format === 'cbz' ||
        e.format === 'zip' ||
        e.format === 'pdf' ||
        e.format === 'epub' ||
        e.format === 'cbr' ||
        e.format === 'rar'
      ) {
        const clean = e.name.replace(/\.(cbz|zip|pdf|epub|cbr|rar)$/i, '');
        const label = prefix ? `${prefix} / ${clean}` : clean;
        chapters.push({
          id: e.id,
          mangaId,
          title: label,
          number: 0,
          volume: '',
          language: '',
          sourceType: 'gdrive',
          sourceId: 'gdrive',
          pathOrId: e.id,
          format: e.format,
          pageCount: 0,
          isOffline: e.isCached,
        });
      } else if (e.isFolder) {
        subfolders.push(e);
      }
    }

    if (subfolders.length > 0 && depth < 2) {
      const sample = await this.listDriveFolder(subfolders[0].id).catch(() => []);
      const hasNested = sample.some(
        (s) =>
          s.isFolder ||
          s.format === 'cbz' ||
          s.format === 'zip' ||
          s.format === 'pdf' ||
          s.format === 'epub' ||
          s.format === 'cbr' ||
          s.format === 'rar',
      );
      if (!hasNested) {
        for (const sf of subfolders) {
          const label = prefix ? `${prefix} / ${sf.name}` : sf.name;
          chapters.push({
            id: sf.id,
            mangaId,
            title: label,
            number: 0,
            volume: '',
            language: '',
            sourceType: 'gdrive',
            sourceId: 'gdrive',
            pathOrId: sf.id,
            format: 'folder',
            pageCount: 0,
            isOffline: false,
          });
        }
      } else {
        const nested = await Promise.all(
          subfolders.map((sf) => {
            const label = prefix ? `${prefix} / ${sf.name}` : sf.name;
            return this.collectDriveChapters(mangaId, sf.id, label, depth + 1).catch(() => [] as Chapter[]);
          }),
        );
        for (const list of nested) chapters.push(...list);
      }
    }

    if (imgCount > 0) {
      chapters.unshift({
        id: folderId,
        mangaId,
        title: prefix || 'Capítulo 1',
        number: 1,
        volume: '',
        language: '',
        sourceType: 'gdrive',
        sourceId: 'gdrive',
        pathOrId: folderId,
        format: 'folder',
        pageCount: imgCount,
        isOffline: false,
      });
    }

    return chapters.map((ch, idx) => ({ ...ch, number: idx + 1 }));
  }

  async getPages(chapter: Chapter): Promise<Page[]> {
    if (chapter.sourceType === 'local') {
      if (chapter.format === 'folder') {
        const raw = localStorage.getItem(`ink_web_imgset_${chapter.pathOrId}`);
        const keys = raw ? (JSON.parse(raw) as string[]) : [];
        const pages: Page[] = [];
        for (let i = 0; i < keys.length; i++) {
          const blob = await this.getBlob(keys[i]);
          if (blob) {
            pages.push({ index: i, url: URL.createObjectURL(blob), format: 'image', name: `Página ${i + 1}` });
          }
        }
        return pages;
      }
      const blob = await this.getBlob(chapter.pathOrId);
      if (!blob) throw new Error('Archivo no encontrado en el almacenamiento del navegador.');
      return this.extractPagesFromBlob(blob, chapter.format);
    }

    if (chapter.sourceType === 'gdrive') {
      if (chapter.format === 'folder') {
        const entries = (await this.listDriveFolder(chapter.pathOrId)).filter((e) => e.format === 'image');
        const pages: Page[] = [];
        for (let i = 0; i < entries.length; i++) {
          const rec = await this.downloadDriveBuffer(entries[i].id);
          const blob = new Blob([rec.buffer], { type: rec.type || 'image/jpeg' });
          pages.push({ index: i, url: URL.createObjectURL(blob), format: 'image', name: entries[i].name });
        }
        return pages;
      }
      const cacheKey = `gdrive_${chapter.pathOrId}`;
      const rec = await this.downloadDriveBuffer(chapter.pathOrId);
      try {
        return await this.extractPagesFromBuffer(rec.buffer, chapter.format, rec.type);
      } catch {
        // If cached buffer failed to parse, purge and re-download fresh directly in memory
        await this.deleteBlob(cacheKey);
        const fresh = await this.downloadDriveBuffer(chapter.pathOrId, true);
        return this.extractPagesFromBuffer(fresh.buffer, chapter.format, fresh.type);
      }
    }

    if (chapter.sourceId === 'mangadex') {
      this.emitReaderProgress('Cargando páginas de MangaDex...', 30);
      const params = new URLSearchParams({ action: 'mangadex-pages', chapterId: chapter.pathOrId });
      const resp = await fetch(`${SOURCE_PROXY_URL}?${params.toString()}`);
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) throw new Error(data.error || `MangaDex HTTP ${resp.status}`);
      return (data.pages ?? []) as Page[];
    }

    if (chapter.sourceId.startsWith('web_')) {
      this.emitReaderProgress('Cargando páginas de la fuente web...', 30);
      const s = await this.getSettings();
      const cs = (s.customSources ?? []).find((c) => `web_${c.id}` === chapter.sourceId);
      if (!cs) throw new Error('Fuente web no encontrada');
      const params = new URLSearchParams({
        action: 'pages',
        baseUrl: cs.baseUrl,
        path: chapter.pathOrId,
      });
      const resp = await fetch(`${SOURCE_PROXY_URL}?${params.toString()}`);
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) throw new Error(data.error || `Fuente web HTTP ${resp.status}`);
      return (data.pages ?? []) as Page[];
    }

    return [];
  }

  private async extractPagesFromBuffer(buffer: ArrayBuffer, format: string, mimeType = ''): Promise<Page[]> {
    const bytes = new Uint8Array(buffer);
    const isPdfMagic = bytes.length >= 4 && bytes[0] === 0x25 && bytes[1] === 0x50 && bytes[2] === 0x44 && bytes[3] === 0x46;
    const isZipMagic = bytes.length >= 2 && bytes[0] === 0x50 && bytes[1] === 0x4b;
    const isRarMagic = bytes.length >= 4 && bytes[0] === 0x52 && bytes[1] === 0x61 && bytes[2] === 0x72 && bytes[3] === 0x21;

    if (format === 'pdf' || isPdfMagic) {
      const pdfBlob = new Blob([buffer], { type: mimeType || 'application/pdf' });
      return [{ index: 0, url: URL.createObjectURL(pdfBlob), format: 'pdf', name: 'Documento.pdf' }];
    }
    if (format === 'image') {
      const imgBlob = new Blob([buffer], { type: mimeType || 'image/jpeg' });
      return [{ index: 0, url: URL.createObjectURL(imgBlob), format: 'image', name: 'Página 1' }];
    }
    if (isRarMagic) {
      throw new Error(
        'Este archivo es formato RAR (.cbr/.rar). El navegador solo soporta .cbz, .zip, .epub, .pdf o imágenes — conviértelo a .cbz para leerlo aquí.',
      );
    }
    if (!isZipMagic && (format === 'cbr' || format === 'rar')) {
      throw new Error(
        'Formato comprimido no soportado en el navegador (.cbr/.rar). Conviértelo a .cbz o .pdf para leerlo.',
      );
    }
    // Load directly from Uint8Array (zero FileReader / Blob I/O -> immune to iOS Safari NotReadableError)
    // Works for .cbz, .zip, .epub, and ZIP-backed .cbr files!
    this.emitReaderProgress('Abriendo archivo...', 72);
    const zip = await JSZip.loadAsync(bytes);
    const names = Object.keys(zip.files)
      .filter((k) => !zip.files[k].dir && !k.includes('__MACOSX') && isImageName(k))
      .sort(naturalCompare);
    if (names.length === 0) {
      throw new Error('No se encontraron imágenes legibles dentro de este archivo.');
    }
    const pages: Page[] = [];
    for (let i = 0; i < names.length; i++) {
      const ext = names[i].split('.').pop()?.toLowerCase() ?? 'jpg';
      const mime = ext === 'png' ? 'image/png' : ext === 'webp' ? 'image/webp' : ext === 'gif' ? 'image/gif' : 'image/jpeg';
      const imgBytes = await zip.files[names[i]].async('uint8array');
      const imgBlob = new Blob([imgBytes], { type: mime });
      pages.push({
        index: i,
        url: URL.createObjectURL(imgBlob),
        format: 'image',
        name: names[i],
      });
      if (i % 10 === 0 || i === names.length - 1) {
        const pct = 72 + Math.round(((i + 1) / names.length) * 28);
        this.emitReaderProgress(`Preparando páginas (${i + 1}/${names.length})...`, pct);
        await new Promise((r) => setTimeout(r, 0));
      }
    }
    return pages;
  }

  private async extractPagesFromBlob(blob: Blob, format: string): Promise<Page[]> {
    const buffer = await blob.arrayBuffer();
    return this.extractPagesFromBuffer(buffer, format, blob.type);
  }

  // ---------- Progress ----------

  private loadProgressStore(): Record<string, ReadingProgress> {
    try {
      const raw = localStorage.getItem(KEY_PROGRESS);
      return raw ? (JSON.parse(raw) as Record<string, ReadingProgress>) : {};
    } catch {
      return {};
    }
  }

  async saveProgress(progress: ReadingProgress): Promise<void> {
    const store = this.loadProgressStore();
    store[`${progress.mangaId}::${progress.chapterId}`] = progress;
    localStorage.setItem(KEY_PROGRESS, JSON.stringify(store));
    const lib = await this.getLibrary();
    const item = lib.find((i) => i.id === progress.mangaId);
    if (item) {
      item.lastReadAt = progress.updatedAt;
      this.saveLibrary(lib);
    }
  }

  async getChapterProgress(mangaId: string, chapterId: string): Promise<ReadingProgress | null> {
    const store = this.loadProgressStore();
    return store[`${mangaId}::${chapterId}`] ?? null;
  }

  async getLatestProgressMap(): Promise<Record<string, ReadingProgress>> {
    const store = this.loadProgressStore();
    const latest: Record<string, ReadingProgress> = {};
    for (const p of Object.values(store)) {
      const cur = latest[p.mangaId];
      if (!cur || p.updatedAt > cur.updatedAt) {
        latest[p.mangaId] = p;
      }
    }
    return latest;
  }

  // ---------- Sources (MangaDex + Custom Web + OPDS + AniList Covers) ----------

  async listSources(): Promise<SourceInfo[]> {
    const s = await this.getSettings();
    const list: SourceInfo[] = [
      {
        id: 'mangadex',
        name: 'MangaDex',
        type: 'mangadex',
        description: 'API oficial v5 (compatible con navegador)',
        baseUrl: 'https://mangadex.org',
      },
    ];
    for (const cs of s.customSources ?? []) {
      list.push({
        id: `web_${cs.id}`,
        name: cs.name,
        type: 'custom',
        description: cs.baseUrl,
        baseUrl: cs.baseUrl,
      });
    }
    for (const feed of s.opdsFeeds ?? []) {
      list.push({
        id: `opds_${feed.id}`,
        name: feed.name,
        type: 'opds',
        description: feed.url,
        baseUrl: feed.url,
      });
    }
    return list;
  }

  async addCustomSource(name: string, baseUrl: string): Promise<SourceInfo[]> {
    const s = await this.getSettings();
    const cleanUrl = baseUrl.trim().replace(/\/+$/, '');
    const id = `${Date.now()}`;
    s.customSources = [...(s.customSources ?? []), { id, name: name.trim(), baseUrl: cleanUrl }];
    await this.saveSettings(s);
    return this.listSources();
  }

  async removeCustomSource(sourceId: string): Promise<SourceInfo[]> {
    const s = await this.getSettings();
    s.customSources = (s.customSources ?? []).filter((c) => c.id !== sourceId && `web_${c.id}` !== sourceId);
    await this.saveSettings(s);
    return this.listSources();
  }

  async addOPDSFeed(name: string, url: string, username: string, password: string): Promise<SourceInfo[]> {
    const s = await this.getSettings();
    const id = `${Date.now()}`;
    s.opdsFeeds = [...(s.opdsFeeds ?? []), { id, name: name.trim(), url: url.trim(), username, password }];
    await this.saveSettings(s);
    return this.listSources();
  }

  async removeOPDSFeed(feedId: string): Promise<SourceInfo[]> {
    const s = await this.getSettings();
    s.opdsFeeds = (s.opdsFeeds ?? []).filter((f) => f.id !== feedId && `opds_${f.id}` !== feedId);
    await this.saveSettings(s);
    return this.listSources();
  }

  async searchSource(sourceId: string, query: string, page = 1): Promise<MangaSearchResult[]> {
    if (sourceId === 'mangadex') {
      const params = new URLSearchParams({
        action: 'mangadex-search',
        q: query.trim(),
        page: String(page),
      });
      const resp = await fetch(`${SOURCE_PROXY_URL}?${params.toString()}`);
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) throw new Error(data.error || `MangaDex HTTP ${resp.status}`);
      return (data.items ?? []).map((d: any) => ({
        id: String(d.id),
        sourceId: 'mangadex',
        sourceType: 'mangadex',
        title: String(d.title || 'Sin título'),
        description: String(d.description || ''),
        coverUrl: String(d.coverUrl || ''),
        author: String(d.author || ''),
        status: String(d.status || ''),
        tags: [],
      }));
    }

    if (sourceId.startsWith('web_')) {
      const s = await this.getSettings();
      const cs = (s.customSources ?? []).find((c) => `web_${c.id}` === sourceId);
      if (!cs) throw new Error('Fuente web no encontrada');
      const params = new URLSearchParams({
        action: 'search',
        baseUrl: cs.baseUrl,
        q: query.trim(),
      });
      const resp = await fetch(`${SOURCE_PROXY_URL}?${params.toString()}`);
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok) throw new Error(data.error || `Error buscando en ${cs.name} (${resp.status})`);
      return (data.items ?? []).map((d: any) => ({
        id: String(d.id),
        sourceId,
        sourceType: 'custom',
        title: String(d.title || 'Sin título'),
        description: String(d.description || ''),
        coverUrl: String(d.coverUrl || ''),
        author: String(d.author || ''),
        status: '',
        tags: [],
      }));
    }

    throw new Error('Servidores OPDS locales solo se consultan desde la app de Windows o Android.');
  }

  private async getMangaDexChapters(mangaId: string): Promise<Chapter[]> {
    const settings = await this.getSettings();
    const langs = (settings.mangadexLanguages ?? ['es', 'es-la', 'en']).join(',');
    const params = new URLSearchParams({
      action: 'mangadex-chapters',
      mangaId,
      langs,
    });
    const resp = await fetch(`${SOURCE_PROXY_URL}?${params.toString()}`);
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) throw new Error(data.error || `MangaDex HTTP ${resp.status}`);
    return (data.chapters ?? []).map((c: any) => ({
      id: String(c.id),
      mangaId,
      title: String(c.title || 'Capítulo'),
      number: Number(c.number ?? 0),
      volume: String(c.volume ?? ''),
      language: String(c.language ?? ''),
      sourceType: 'mangadex',
      sourceId: 'mangadex',
      pathOrId: String(c.id),
      format: 'remote',
      pageCount: Number(c.pageCount ?? 0),
      isOffline: false,
    }));
  }

  async fetchAniListCover(title: string): Promise<string> {
    const q = title.trim();
    if (!q) return '';
    try {
      const resp = await fetch('https://graphql.anilist.co', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
        body: JSON.stringify({
          query: 'query ($s: String) { Media(search: $s, type: MANGA) { coverImage { large } } }',
          variables: { s: q },
        }),
      });
      if (!resp.ok) return '';
      const json = await resp.json();
      return json?.data?.Media?.coverImage?.large ?? '';
    } catch {
      return '';
    }
  }

  // ---------- Google Drive (Browser / iOS Safari with permanent refresh_token) ----------

  private loadStoredDriveToken(): { accessToken: string; refreshToken?: string; expiresAt: number } | null {
    try {
      const raw = localStorage.getItem(KEY_GDRIVE_TOKEN);
      if (!raw) return null;
      return JSON.parse(raw) as { accessToken: string; refreshToken?: string; expiresAt: number };
    } catch {
      return null;
    }
  }

  private async ensureDriveToken(forceRefresh = false): Promise<string> {
    await this.authReady;
    const stored = this.loadStoredDriveToken();
    if (!stored) return '';
    if (!forceRefresh && stored.accessToken && Date.now() < stored.expiresAt) {
      return stored.accessToken;
    }
    if (!stored.refreshToken) {
      return '';
    }
    try {
      const resp = await fetch(GDRIVE_AUTH_URL, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: 'refresh', refreshToken: stored.refreshToken }),
      });
      const data = await resp.json().catch(() => ({}));
      if (!resp.ok || !data.access_token) {
        if (resp.status === 400 || resp.status === 401) {
          localStorage.removeItem(KEY_GDRIVE_TOKEN);
        }
        return '';
      }
      const expiresIn = Number(data.expires_in ?? 3600);
      localStorage.setItem(
        KEY_GDRIVE_TOKEN,
        JSON.stringify({
          accessToken: data.access_token,
          refreshToken: data.refresh_token || stored.refreshToken,
          expiresAt: Date.now() + Math.max(60, expiresIn - 60) * 1000,
        }),
      );
      return data.access_token as string;
    } catch {
      return '';
    }
  }

  isDriveConnected(): boolean {
    const stored = this.loadStoredDriveToken();
    if (!stored) return false;
    return !!(stored.refreshToken || (stored.accessToken && Date.now() < stored.expiresAt));
  }

  async connectGoogleDrive(): Promise<void> {
    const settings = await this.getSettings();
    let clientId = settings.gdriveClientId?.trim() || DEFAULT_WEB_CLIENT_ID;
    if (clientId === DESKTOP_CLIENT_ID) {
      clientId = DEFAULT_WEB_CLIENT_ID;
    }
    const redirectUri = new URL('./', document.baseURI).href;
    const params = new URLSearchParams({
      client_id: clientId,
      redirect_uri: redirectUri,
      response_type: 'code',
      access_type: 'offline',
      include_granted_scopes: 'true',
      scope: 'https://www.googleapis.com/auth/drive.readonly https://www.googleapis.com/auth/drive.file',
      prompt: 'consent',
    });
    window.location.href = `https://accounts.google.com/o/oauth2/v2/auth?${params.toString()}`;
  }

  async openGoogleDrivePicker(): Promise<DriveEntry[]> {
    const token = await this.ensureDriveToken();
    if (!token) {
      await this.connectGoogleDrive();
      return [];
    }
    const gapi = (window as unknown as { gapi?: any }).gapi;
    if (!gapi) {
      throw new Error('Google Picker aún está cargando, intenta en 2 segundos');
    }
    await new Promise<void>((resolve, reject) => {
      gapi.load('picker', { callback: resolve, onerror: reject });
    });
    const googleObj = (window as unknown as { google?: any }).google;
    if (!googleObj?.picker) {
      throw new Error('No se pudo inicializar Google Picker');
    }
    return new Promise<DriveEntry[]>((resolve) => {
      const docsView = new googleObj.picker.DocsView(googleObj.picker.ViewId.DOCS)
        .setIncludeFolders(true)
        .setSelectFolderEnabled(true);

      const picker = new googleObj.picker.PickerBuilder()
        .enableFeature(googleObj.picker.Feature.MULTISELECT_ENABLED)
        .setOAuthToken(token)
        .setAppId('276262269814')
        .addView(docsView)
        .setCallback((data: any) => {
          if (data.action === googleObj.picker.Action.PICKED) {
            const docs = (data.docs ?? []) as any[];
            const picked: DriveEntry[] = docs.map((d) => {
              const name = String(d.name ?? 'Sin nombre');
              const mime = String(d.mimeType ?? '');
              const isFolder = mime === 'application/vnd.google-apps.folder';
              const ext = name.split('.').pop()?.toLowerCase() ?? '';
              let format = isFolder ? 'folder' : ext === 'pdf' ? 'pdf' : ext === 'zip' ? 'zip' : 'cbz';
              if (!isFolder && mime.startsWith('image/')) format = 'image';
              return {
                id: String(d.id),
                name,
                mimeType: mime,
                isFolder,
                size: Number(d.sizeBytes ?? 0),
                modifiedTime: '',
                format,
                isCached: false,
                thumbnailUrl: String(d.iconUrl ?? ''),
              };
            });
            resolve(picked);
          } else if (data.action === googleObj.picker.Action.CANCEL) {
            resolve([]);
          }
        })
        .build();
      picker.setVisible(true);
    });
  }

  async disconnectGoogleDrive(): Promise<void> {
    localStorage.removeItem(KEY_GDRIVE_TOKEN);
  }

  async listDriveFolder(folderId: string): Promise<DriveEntry[]> {
    let token = await this.ensureDriveToken();
    if (!token) throw new Error('Conecta tu Google Drive primero');
    const fid = folderId || 'root';
    const params = new URLSearchParams({
      q: `'${fid}' in parents and trashed = false`,
      fields: 'files(id,name,mimeType,size,modifiedTime,thumbnailLink,shortcutDetails)',
      pageSize: '500',
      orderBy: 'folder,name',
      supportsAllDrives: 'true',
      includeItemsFromAllDrives: 'true',
    });
    let resp = await fetch(`https://www.googleapis.com/drive/v3/files?${params.toString()}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (resp.status === 401) {
      token = await this.ensureDriveToken(true);
      if (token) {
        resp = await fetch(`https://www.googleapis.com/drive/v3/files?${params.toString()}`, {
          headers: { Authorization: `Bearer ${token}` },
        });
      }
    }
    if (resp.status === 401) {
      localStorage.removeItem(KEY_GDRIVE_TOKEN);
      throw new Error('Tu sesión de Google Drive expiró. Toca "Reconectar Google Drive".');
    }
    if (!resp.ok) throw new Error(`Google Drive HTTP ${resp.status}`);
    const payload = await resp.json();
    const cachedKeys = new Set(await this.listBlobKeys());
    const out: DriveEntry[] = [];
    for (const f of payload.files ?? []) {
      let id = f.id as string;
      let mime = f.mimeType as string;
      if (mime === 'application/vnd.google-apps.shortcut' && f.shortcutDetails) {
        id = f.shortcutDetails.targetId || id;
        mime = f.shortcutDetails.targetMimeType || mime;
      }
      const isFolder = mime === 'application/vnd.google-apps.folder';
      const name = f.name as string;
      const ext = name.split('.').pop()?.toLowerCase() ?? '';
      let format = 'other';
      if (isFolder) format = 'folder';
      else if (ext === 'cbz' || mime === 'application/x-cbz') format = 'cbz';
      else if (ext === 'zip' || mime === 'application/zip' || mime === 'application/x-zip-compressed') format = 'zip';
      else if (ext === 'pdf' || mime === 'application/pdf') format = 'pdf';
      else if (ext === 'epub' || mime === 'application/epub+zip') format = 'epub';
      else if (ext === 'cbr' || mime === 'application/x-cbr' || mime === 'application/vnd.comicbook-rar') format = 'cbr';
      else if (ext === 'rar' || mime === 'application/x-rar-compressed' || mime === 'application/vnd.rar') format = 'rar';
      else if (isImageName(name) || mime.startsWith('image/')) format = 'image';

      if (!isFolder && format === 'other') continue;
      out.push({
        id,
        name,
        mimeType: mime,
        isFolder,
        size: Number(f.size ?? 0),
        modifiedTime: f.modifiedTime ?? '',
        format,
        isCached: cachedKeys.has(`gdrive_${id}`),
        thumbnailUrl: f.thumbnailLink ?? '',
      });
    }
    return out.sort((a, b) => (a.isFolder !== b.isFolder ? (a.isFolder ? -1 : 1) : naturalCompare(a.name, b.name)));
  }

  private emitReaderProgress(label: string, percent: number): void {
    window.dispatchEvent(
      new CustomEvent('ink:reader-progress', {
        detail: { label, percent: Math.min(100, Math.max(0, Math.round(percent))) },
      }),
    );
  }

  private async downloadDriveBuffer(fileId: string, skipCache = false): Promise<{ buffer: ArrayBuffer; type: string }> {
    const cacheKey = `gdrive_${fileId}`;
    if (!skipCache) {
      this.emitReaderProgress('Verificando caché offline...', 5);
      const existing = await this.getBuffer(cacheKey);
      if (existing) {
        this.emitReaderProgress('Cargado desde caché offline', 70);
        return existing;
      }
    }
    let token = await this.ensureDriveToken();
    if (!token) throw new Error('Sesión de Google Drive expirada. Vuelve a conectar Google Drive.');
    this.emitReaderProgress('Conectando con Google Drive...', 8);
    let resp = await fetch(`https://www.googleapis.com/drive/v3/files/${encodeURIComponent(fileId)}?alt=media`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (resp.status === 401) {
      token = await this.ensureDriveToken(true);
      if (token) {
        resp = await fetch(`https://www.googleapis.com/drive/v3/files/${encodeURIComponent(fileId)}?alt=media`, {
          headers: { Authorization: `Bearer ${token}` },
        });
      }
    }
    if (resp.status === 401) {
      localStorage.removeItem(KEY_GDRIVE_TOKEN);
      throw new Error('Sesión de Google Drive expirada. Vuelve a conectar Google Drive.');
    }
    if (!resp.ok) throw new Error(`Drive download HTTP ${resp.status}`);
    const type = resp.headers.get('content-type') || 'application/octet-stream';
    const totalBytes = Number(resp.headers.get('content-length') || '0');

    let buffer: ArrayBuffer;
    if (resp.body && typeof resp.body.getReader === 'function') {
      const reader = resp.body.getReader();
      const chunks: Uint8Array[] = [];
      let received = 0;
      let lastEmit = 0;
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        if (value) {
          chunks.push(value);
          received += value.byteLength;
          const now = Date.now();
          if (now - lastEmit >= 120) {
            lastEmit = now;
            const mb = (received / (1024 * 1024)).toFixed(1);
            if (totalBytes > 0) {
              const totalMb = (totalBytes / (1024 * 1024)).toFixed(1);
              const pct = 10 + Math.round((received / totalBytes) * 60);
              this.emitReaderProgress(`Descargando tomo... ${mb} / ${totalMb} MB`, pct);
            } else {
              this.emitReaderProgress(`Descargando tomo... ${mb} MB`, 40);
            }
          }
        }
      }
      const combined = new Uint8Array(received);
      let offset = 0;
      for (const c of chunks) {
        combined.set(c, offset);
        offset += c.byteLength;
      }
      buffer = combined.buffer;
    } else {
      this.emitReaderProgress('Descargando tomo de Google Drive...', 40);
      buffer = await resp.arrayBuffer();
    }

    this.emitReaderProgress('Descarga completa', 70);
    await this.putBuffer(cacheKey, buffer, type);
    return { buffer, type };
  }

  async cacheDriveFile(fileId: string): Promise<string> {
    await this.downloadDriveBuffer(fileId);
    return 'cached';
  }

  private async findDriveSyncFileId(token: string): Promise<string> {
    const params = new URLSearchParams({
      q: "name = 'ink-sync.json' and trashed = false",
      fields: 'files(id)',
      pageSize: '1',
    });
    const resp = await fetch(`https://www.googleapis.com/drive/v3/files?${params.toString()}`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!resp.ok) return '';
    const data = await resp.json();
    return data.files?.[0]?.id ?? '';
  }

  async readDriveSyncJSON(): Promise<string> {
    const token = await this.ensureDriveToken();
    if (!token) return '';
    const fileId = await this.findDriveSyncFileId(token);
    if (!fileId) return '';
    const resp = await fetch(`https://www.googleapis.com/drive/v3/files/${encodeURIComponent(fileId)}?alt=media`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!resp.ok) return '';
    return resp.text();
  }

  async writeDriveSyncJSON(payload: string): Promise<void> {
    const token = await this.ensureDriveToken();
    if (!token) return;
    const fileId = await this.findDriveSyncFileId(token);
    if (fileId) {
      const resp = await fetch(
        `https://www.googleapis.com/upload/drive/v3/files/${encodeURIComponent(fileId)}?uploadType=media`,
        {
          method: 'PATCH',
          headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
          body: payload,
        },
      );
      if (!resp.ok) throw new Error(`Drive sync update HTTP ${resp.status}`);
      return;
    }
    const boundary = 'ink_sync_boundary_7f9a';
    const body =
      `--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n` +
      `{"name":"ink-sync.json","mimeType":"application/json"}\r\n` +
      `--${boundary}\r\nContent-Type: application/json\r\n\r\n` +
      `${payload}\r\n--${boundary}--`;
    const resp = await fetch('https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart', {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': `multipart/related; boundary=${boundary}`,
      },
      body,
    });
    if (!resp.ok) throw new Error(`Drive sync create HTTP ${resp.status}`);
  }

  private emitImportProgress(label: string, percent: number, done = false): void {
    window.dispatchEvent(
      new CustomEvent('ink:import-progress', {
        detail: { visible: true, done, label, percent: Math.min(100, Math.max(0, Math.round(percent))) },
      }),
    );
  }

  async importDriveFolderToLibrary(folderId: string): Promise<LibraryItem[]> {
    this.emitImportProgress('Leyendo carpeta de Google Drive...', 8, false);
    // Ensure the parent container folder itself is not kept as a single manga card
    await this.removeFromLibrary(`gdrive_${folderId}`);
    const entries = await this.listDriveFolder(folderId);
    const valid = entries.filter((e) => e.isFolder || e.format === 'cbz' || e.format === 'zip' || e.format === 'pdf');
    const total = valid.length;
    const now = Math.floor(Date.now() / 1000);
    for (let i = 0; i < total; i++) {
      const e = valid[i];
      const title = e.name.replace(/\.(cbz|zip|pdf)$/i, '');
      await this.addToLibrary({
        id: `gdrive_${e.id}`,
        title,
        sourceType: 'gdrive',
        sourceId: 'gdrive',
        pathOrId: e.id,
        format: e.format,
        coverUrl: e.thumbnailUrl || '',
        description: '',
        author: '',
        addedAt: now,
        lastReadAt: 0,
      });
      const pct = 10 + ((i + 1) / Math.max(1, total)) * 25;
      this.emitImportProgress(`Importando mangas (${i + 1}/${total})...`, pct, false);
    }
    if (total === 0) {
      this.emitImportProgress('No se encontraron mangas en esta carpeta', 100, true);
      return this.getLibrary();
    }
    // Fetch HD covers from AniList in background with live progress bar
    void (async () => {
      for (let i = 0; i < total; i++) {
        const e = valid[i];
        const title = e.name.replace(/\.(cbz|zip|pdf)$/i, '');
        const pct = 35 + ((i + 1) / total) * 65;
        this.emitImportProgress(`Portadas HD (${i + 1}/${total}): ${title}`, pct, false);
        const cover = await this.fetchAniListCover(title);
        if (cover) {
          const lib = await this.getLibrary();
          const item = lib.find((it) => it.id === `gdrive_${e.id}`);
          if (item && !item.coverUrl) {
            item.coverUrl = cover;
            this.saveLibrary(lib);
            window.dispatchEvent(new CustomEvent('ink:library-updated'));
          }
        }
      }
      this.emitImportProgress(`✓ ${total} manga(s) importados con portadas HD`, 100, true);
    })();
    return this.getLibrary();
  }

  async addDriveItemToLibrary(entry: DriveEntry): Promise<LibraryItem[]> {
    if (entry.isFolder) {
      const children = await this.listDriveFolder(entry.id).catch(() => []);
      const hasImages = children.some((c) => c.format === 'image');
      const subfolders = children.filter((c) => c.isFolder);
      if (!hasImages && subfolders.length > 0) {
        const sample = await this.listDriveFolder(subfolders[0].id).catch(() => []);
        const isContainer =
          sample.some((s) => s.isFolder || s.format === 'cbz' || s.format === 'zip' || s.format === 'pdf') ||
          subfolders.length >= 2;
        if (isContainer) {
          return this.importDriveFolderToLibrary(entry.id);
        }
      }
    }
    const title = entry.name.replace(/\.(cbz|zip|pdf)$/i, '');
    const coverUrl = (await this.fetchAniListCover(title)) || entry.thumbnailUrl || '';
    await this.addToLibrary({
      id: `gdrive_${entry.id}`,
      title,
      sourceType: 'gdrive',
      sourceId: 'gdrive',
      pathOrId: entry.id,
      format: entry.format,
      coverUrl,
      description: '',
      author: '',
      addedAt: Math.floor(Date.now() / 1000),
      lastReadAt: 0,
    });
    return this.getLibrary();
  }

  // ---------- Cache & Misc ----------

  async getCacheStats(): Promise<CacheStats> {
    const keys = await this.listBlobKeys();
    return { totalFiles: keys.length, totalBytes: 0, cacheDir: 'IndexedDB (Navegador)' };
  }

  async clearCache(): Promise<void> {
    await this.clearBlobs();
  }

  async getChapterUpdates(): Promise<Record<string, ChapterUpdate>> {
    return {};
  }

  async checkForNewChapters(): Promise<ChapterUpdate[]> {
    return [];
  }
}
