import { Injectable, signal } from '@angular/core';
import { AppSettings, LibraryItem, ReadingProgress } from '../models/ink.models';

export interface SyncSnapshot {
  version: number;
  updatedAt: number;
  gdriveRootFolderId?: string;
  gdriveRootFolderName?: string;
  theme?: AppSettings['theme'];
  defaultReadingMode?: AppSettings['defaultReadingMode'];
  defaultZoomMode?: AppSettings['defaultZoomMode'];
  library: LibraryItem[];
  progress: Record<string, ReadingProgress>;
}

export interface InkAccountSession {
  accessToken: string;
  refreshToken: string;
  expiresAt: number;
  userId: string;
  email: string;
}

const SUPABASE_URL = 'https://vbtgedixzoxatxzolhfw.supabase.co';
const SUPABASE_ANON_KEY = 'sb_publishable_lDOytNfGGzmWPF2gUFszQg_Dwxu_CPL';
const KEY_SUPABASE_SESSION = 'ink_supabase_session_v1';
const KEY_LAST_SYNC = 'ink_last_sync_at';

export function mergeSnapshots(local: SyncSnapshot, remote: SyncSnapshot | null): SyncSnapshot {
  if (!remote) return local;

  const libMap = new Map<string, LibraryItem>();
  for (const item of remote.library ?? []) {
    if (item.sourceType === 'local') continue;
    libMap.set(item.id, item);
  }
  for (const item of local.library ?? []) {
    if (item.sourceType === 'local') continue;
    const prev = libMap.get(item.id);
    if (!prev) {
      libMap.set(item.id, item);
    } else {
      libMap.set(item.id, {
        ...prev,
        ...item,
        coverUrl: item.coverUrl || prev.coverUrl || '',
        lastReadAt: Math.max(item.lastReadAt || 0, prev.lastReadAt || 0),
        addedAt: Math.min(item.addedAt || Date.now(), prev.addedAt || Date.now()),
      });
    }
  }

  const mergedProgress: Record<string, ReadingProgress> = { ...(remote.progress ?? {}) };
  for (const [mangaId, lp] of Object.entries(local.progress ?? {})) {
    const rp = mergedProgress[mangaId];
    if (!rp || (lp.updatedAt || 0) >= (rp.updatedAt || 0)) {
      mergedProgress[mangaId] = lp;
    }
  }

  const localRoot = local.gdriveRootFolderId && local.gdriveRootFolderId !== 'root' ? local.gdriveRootFolderId : '';
  const remoteRoot = remote.gdriveRootFolderId && remote.gdriveRootFolderId !== 'root' ? remote.gdriveRootFolderId : '';

  return {
    version: 1,
    updatedAt: Math.floor(Date.now() / 1000),
    gdriveRootFolderId: localRoot || remoteRoot || 'root',
    gdriveRootFolderName: localRoot
      ? local.gdriveRootFolderName || 'Mangas'
      : remoteRoot
        ? remote.gdriveRootFolderName || 'Mangas'
        : 'Mi Unidad',
    theme: local.theme ?? remote.theme ?? 'dark',
    defaultReadingMode: local.defaultReadingMode ?? remote.defaultReadingMode ?? 'webtoon',
    defaultZoomMode: local.defaultZoomMode ?? remote.defaultZoomMode ?? 'fit-width',
    library: Array.from(libMap.values()),
    progress: mergedProgress,
  };
}

@Injectable({ providedIn: 'root' })
export class CloudSyncService {
  readonly session = signal<InkAccountSession | null>(this.loadSession());
  readonly syncing = signal(false);
  readonly lastSyncAt = signal<number>(Number(localStorage.getItem(KEY_LAST_SYNC) || '0'));
  readonly recoveryToken = signal<string>('');

  constructor() {
    this.captureRecoveryHash();
  }

  private captureRecoveryHash(): void {
    try {
      const hash = window.location.hash;
      if (!hash || !hash.includes('type=recovery') || !hash.includes('access_token=')) return;
      const params = new URLSearchParams(hash.substring(1));
      const token = params.get('access_token');
      if (token) {
        this.recoveryToken.set(token);
        history.replaceState(null, '', window.location.pathname + window.location.search);
      }
    } catch {
      // ignore
    }
  }

  private loadSession(): InkAccountSession | null {
    try {
      const raw = localStorage.getItem(KEY_SUPABASE_SESSION);
      return raw ? (JSON.parse(raw) as InkAccountSession) : null;
    } catch {
      return null;
    }
  }

  private saveSession(s: InkAccountSession | null): void {
    this.session.set(s);
    if (s) localStorage.setItem(KEY_SUPABASE_SESSION, JSON.stringify(s));
    else localStorage.removeItem(KEY_SUPABASE_SESSION);
  }

  private markSynced(): void {
    const now = Math.floor(Date.now() / 1000);
    this.lastSyncAt.set(now);
    localStorage.setItem(KEY_LAST_SYNC, String(now));
  }

  private authHeaders(token?: string): Record<string, string> {
    const h: Record<string, string> = {
      apikey: SUPABASE_ANON_KEY,
      'Content-Type': 'application/json',
    };
    if (token) h['Authorization'] = `Bearer ${token}`;
    return h;
  }

  async signUp(email: string, password: string): Promise<{ needsConfirmation: boolean }> {
    const resp = await fetch(`${SUPABASE_URL}/auth/v1/signup`, {
      method: 'POST',
      headers: this.authHeaders(),
      body: JSON.stringify({ email: email.trim(), password }),
    });
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) {
      throw new Error(data.msg || data.error_description || data.message || `Error registro (${resp.status})`);
    }
    if (data.access_token && data.user?.id) {
      this.saveSession({
        accessToken: data.access_token,
        refreshToken: data.refresh_token || '',
        expiresAt: Math.floor(Date.now() / 1000) + Number(data.expires_in || 3600),
        userId: data.user.id,
        email: data.user.email || email.trim(),
      });
      return { needsConfirmation: false };
    }
    return { needsConfirmation: true };
  }

  async signIn(email: string, password: string): Promise<void> {
    const resp = await fetch(`${SUPABASE_URL}/auth/v1/token?grant_type=password`, {
      method: 'POST',
      headers: this.authHeaders(),
      body: JSON.stringify({ email: email.trim(), password }),
    });
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok || !data.access_token) {
      throw new Error(data.error_description || data.msg || data.message || 'Correo o contraseña incorrectos');
    }
    this.saveSession({
      accessToken: data.access_token,
      refreshToken: data.refresh_token || '',
      expiresAt: Math.floor(Date.now() / 1000) + Number(data.expires_in || 3600),
      userId: data.user?.id || '',
      email: data.user?.email || email.trim(),
    });
  }

  signOut(): void {
    this.saveSession(null);
  }

  async sendPasswordReset(email: string): Promise<void> {
    const redirectTo = window.location.protocol.startsWith('http')
      ? new URL('./', document.baseURI).href
      : 'https://cris7ianback.github.io/ink_/';
    const resp = await fetch(
      `${SUPABASE_URL}/auth/v1/recover?redirect_to=${encodeURIComponent(redirectTo)}`,
      {
        method: 'POST',
        headers: this.authHeaders(),
        body: JSON.stringify({ email: email.trim(), redirect_to: redirectTo }),
      },
    );
    if (!resp.ok) {
      const data = await resp.json().catch(() => ({}));
      throw new Error(data.msg || data.error_description || data.message || `Error al enviar correo (${resp.status})`);
    }
  }

  async completePasswordReset(newPassword: string): Promise<void> {
    const token = this.recoveryToken();
    if (!token) throw new Error('Enlace de recuperación inválido o expirado');
    const resp = await fetch(`${SUPABASE_URL}/auth/v1/user`, {
      method: 'PUT',
      headers: this.authHeaders(token),
      body: JSON.stringify({ password: newPassword }),
    });
    const data = await resp.json().catch(() => ({}));
    if (!resp.ok) {
      throw new Error(data.msg || data.error_description || data.message || `Error al actualizar contraseña (${resp.status})`);
    }
    this.recoveryToken.set('');
  }

  cancelPasswordReset(): void {
    this.recoveryToken.set('');
  }

  private async ensureValidSession(): Promise<InkAccountSession | null> {
    const cur = this.session();
    if (!cur) return null;
    const now = Math.floor(Date.now() / 1000);
    if (cur.expiresAt > now + 60) return cur;
    if (!cur.refreshToken) {
      this.saveSession(null);
      return null;
    }
    const resp = await fetch(`${SUPABASE_URL}/auth/v1/token?grant_type=refresh_token`, {
      method: 'POST',
      headers: this.authHeaders(),
      body: JSON.stringify({ refresh_token: cur.refreshToken }),
    });
    if (!resp.ok) {
      this.saveSession(null);
      return null;
    }
    const data = await resp.json();
    const refreshed: InkAccountSession = {
      accessToken: data.access_token,
      refreshToken: data.refresh_token || cur.refreshToken,
      expiresAt: now + Number(data.expires_in || 3600),
      userId: data.user?.id || cur.userId,
      email: data.user?.email || cur.email,
    };
    this.saveSession(refreshed);
    return refreshed;
  }

  async syncWithSupabase(localSnapshot: SyncSnapshot): Promise<SyncSnapshot | null> {
    const sess = await this.ensureValidSession();
    if (!sess) return null;

    this.syncing.set(true);
    try {
      // 1. Pull remote state
      const getResp = await fetch(
        `${SUPABASE_URL}/rest/v1/ink_sync_states?user_id=eq.${encodeURIComponent(sess.userId)}&select=payload`,
        { headers: this.authHeaders(sess.accessToken) },
      );
      let remote: SyncSnapshot | null = null;
      if (getResp.ok) {
        const rows = (await getResp.json()) as { payload?: SyncSnapshot }[];
        if (rows.length > 0 && rows[0].payload && typeof rows[0].payload === 'object') {
          remote = rows[0].payload;
        }
      }

      // 2. Merge conflict-free
      const merged = mergeSnapshots(localSnapshot, remote);

      // 3. Push merged state back
      const upsertResp = await fetch(`${SUPABASE_URL}/rest/v1/ink_sync_states?on_conflict=user_id`, {
        method: 'POST',
        headers: {
          ...this.authHeaders(sess.accessToken),
          Prefer: 'resolution=merge-duplicates,return=minimal',
        },
        body: JSON.stringify({
          user_id: sess.userId,
          payload: merged,
          updated_at: new Date().toISOString(),
        }),
      });
      if (!upsertResp.ok) {
        throw new Error(`Supabase sync HTTP ${upsertResp.status}`);
      }
      this.markSynced();
      return merged;
    } finally {
      this.syncing.set(false);
    }
  }

  async syncWithGoogleDrive(
    localSnapshot: SyncSnapshot,
    readRemote: () => Promise<string>,
    writeRemote: (json: string) => Promise<void>,
  ): Promise<SyncSnapshot> {
    this.syncing.set(true);
    try {
      let remote: SyncSnapshot | null = null;
      const raw = await readRemote().catch(() => '');
      if (raw && raw.trim().startsWith('{')) {
        try {
          remote = JSON.parse(raw) as SyncSnapshot;
        } catch {
          remote = null;
        }
      }
      const merged = mergeSnapshots(localSnapshot, remote);
      await writeRemote(JSON.stringify(merged));
      this.markSynced();
      return merged;
    } finally {
      this.syncing.set(false);
    }
  }
}
