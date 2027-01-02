import { Component, HostListener, NgZone, OnInit, computed, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { FormsModule } from '@angular/forms';
import {
  AppSettings,
  CacheStats,
  Chapter,
  ChapterUpdate,
  DriveEntry,
  LibraryItem,
  MangaSearchResult,
  ReadingProgress,
  SourceInfo,
} from './models/ink.models';
import { WailsService } from './services/wails.service';
import { CloudSyncService, SyncSnapshot } from './services/cloud-sync.service';
import { ReaderComponent } from './components/reader/reader.component';

type Tab = 'library' | 'explore' | 'drive' | 'settings';

@Component({
  selector: 'ink-root',
  standalone: true,
  imports: [CommonModule, FormsModule, ReaderComponent],
  template: `
    <div class="app-layout">
      <!-- Sidebar -->
      <aside class="sidebar">
        <div class="brand">
          <img src="logo.png" alt="Ink" class="brand-logo" />
          <span class="brand-name">Ink</span>
        </div>

        <nav class="nav">
          <button [class.active]="tab() === 'library'" (click)="switchTab('library')">
            Biblioteca
          </button>
          <button [class.active]="tab() === 'explore'" (click)="switchTab('explore')">
            Fuentes
          </button>
          <button [class.active]="tab() === 'drive'" (click)="switchTab('drive')">
            Google Drive
          </button>
          <button [class.active]="tab() === 'settings'" (click)="switchTab('settings')">
            Ajustes
          </button>
        </nav>

        <div class="sidebar-footer">
          @if (prefetchStatus().active) {
            <div class="prefetch-pill" [title]="prefetchStatus().current">
              <span class="prefetch-dot"></span>
              <span class="prefetch-text">↓ {{ prefetchStatus().current }}</span>
              <span class="prefetch-count">{{ prefetchStatus().percent }}%</span>
            </div>
          }
          <button class="btn theme-btn" (click)="toggleTheme()">
            {{ settings().theme === 'dark' ? '☀ Modo claro' : '☾ Modo oscuro' }}
          </button>
        </div>
      </aside>

      <!-- Main content -->
      <main class="content">
        @if (toast()) {
          <div class="toast">{{ toast() }}</div>
        }

        @if (syncBanner().visible) {
          <div class="sync-banner" [class.sync-done]="syncBanner().done">
            <div class="sync-row">
              <span>{{ syncBanner().label }}</span>
              <span>{{ syncBanner().percent }}%</span>
            </div>
            <div class="sync-track">
              <div class="sync-fill" [style.width.%]="syncBanner().percent"></div>
            </div>
          </div>
        }

        <!-- LIBRARY TAB -->
        @if (tab() === 'library') {
          <header class="page-header">
            <div>
              <h1>Biblioteca</h1>
              <p class="subtitle">{{ library().length }} títulos disponibles</p>
            </div>
            <div class="header-actions">
              <div class="segmented status-filter">
                <button [class.active]="statusFilter() === 'all'" (click)="statusFilter.set('all')">Todos</button>
                <button [class.active]="statusFilter() === 'reading'" (click)="statusFilter.set('reading')">Leyendo</button>
                <button [class.active]="statusFilter() === 'unread'" (click)="statusFilter.set('unread')">Sin leer</button>
                <button [class.active]="statusFilter() === 'done'" (click)="statusFilter.set('done')">Finalizados</button>
              </div>
              <input
                class="input search-input"
                type="search"
                placeholder="Filtrar biblioteca..."
                [ngModel]="libraryFilter()"
                (ngModelChange)="libraryFilter.set($event)" />
              <button class="btn" (click)="addLocalFolder()">+ Carpeta</button>
              <button class="btn" (click)="openLocalFile()">+ Archivo</button>
              <button class="btn" (click)="checkNewChapters()" [disabled]="checkingUpdates()">
                {{ checkingUpdates() ? 'Buscando...' : '🔔 Nuevos' }}
              </button>
              <button class="btn btn-primary" (click)="rescanLocal()">↻ Escanear</button>
            </div>
          </header>

          @if (readingStats().totalRead > 0 && statusFilter() === 'all' && !libraryFilter().trim()) {
            <div class="stats-strip">
              <span>🔥 Racha: <strong>{{ readingStats().streak }} día(s)</strong></span>
              <span>{{ readingStats().totalRead }} leídos · {{ readingStats().doneMangas }} finalizados</span>
            </div>
          }

          @if (continueReading().length > 0 && statusFilter() === 'all' && !libraryFilter().trim()) {
            @let hero = continueReading()[0];
            @let heroSt = getReadStatus(hero);
            <section class="hero-card" (click)="openMangaDetail(hero)">
              @if (hero.coverUrl) {
                <img class="hero-bg" [src]="hero.coverUrl" alt="" />
              }
              <div class="hero-scrim"></div>
              <div class="hero-content">
                <div class="hero-thumb">
                  @if (hero.coverUrl) {
                    <img [src]="hero.coverUrl" [alt]="hero.title" />
                  } @else {
                    <div class="cover-placeholder">{{ hero.format.toUpperCase() }}</div>
                  }
                </div>
                <div class="hero-info">
                  <span class="hero-eyebrow">SEGUIR LEYENDO</span>
                  <h2 class="hero-title">{{ hero.title }}</h2>
                  <p class="hero-sub">{{ progressMap()[hero.id]?.chapterTitle || hero.sourceType }}</p>
                  <div class="continue-progress-row">
                    <div class="continue-bar"><div class="continue-fill" [style.width.%]="heroSt.pct"></div></div>
                    <span class="continue-pct">{{ heroSt.label }}</span>
                  </div>
                </div>
                <button class="btn btn-primary hero-cta" (click)="$event.stopPropagation(); openMangaDetail(hero)">
                  ▶ Continuar
                </button>
              </div>
            </section>
          }

          @if (continueReading().length > 1 && statusFilter() === 'all' && !libraryFilter().trim()) {
            <section class="continue-section">
              <div class="section-label">Continuar leyendo</div>
              <div class="continue-row">
                @for (item of continueReading(); track item.id) {
                  @let st = getReadStatus(item);
                  <article class="continue-card" (click)="openMangaDetail(item)">
                    <div class="continue-thumb">
                      @if (item.coverUrl) {
                        <img [src]="item.coverUrl" [alt]="item.title" loading="lazy" />
                      } @else {
                        <div class="cover-placeholder">{{ item.format.toUpperCase() }}</div>
                      }
                    </div>
                    <div class="continue-info">
                      <div class="continue-title">{{ item.title }}</div>
                      <div class="continue-sub">{{ progressMap()[item.id]?.chapterTitle || item.sourceType }}</div>
                      <div class="continue-progress-row">
                        <div class="continue-bar">
                          <div class="continue-fill" [style.width.%]="st.pct"></div>
                        </div>
                        <span class="continue-pct">{{ st.label }}</span>
                      </div>
                    </div>
                  </article>
                }
              </div>
            </section>
          }

          @if (filteredLibrary().length === 0) {
            <div class="empty-state">
              <img src="logo.png" alt="Ink" class="empty-logo" />
              <h2>Tu biblioteca está vacía</h2>
              <p>Agrega una carpeta local (imágenes, .cbz, .zip, .pdf), conecta Google Drive o explora MangaDex y OPDS.</p>
              <div class="empty-actions">
                <button class="btn btn-primary" (click)="addLocalFolder()">Añadir carpeta local</button>
                <button class="btn" (click)="switchTab('explore')">Explorar fuentes</button>
              </div>
            </div>
          } @else {
            <div class="manga-grid">
              @for (item of filteredLibrary(); track item.id) {
                <article class="manga-card" (click)="openMangaDetail(item)">
                  <div class="cover-wrap">
                    @if (item.coverUrl) {
                      <img [src]="item.coverUrl" [alt]="item.title" loading="lazy" />
                    } @else {
                      <div class="cover-placeholder">{{ item.format.toUpperCase() }}</div>
                    }
                    <span class="pill cover-badge">{{ item.sourceType }}</span>
                    @let st = getReadStatus(item);
                    <span
                      class="pill status-badge"
                      [class.status-done]="st.kind === 'done'"
                      [class.status-reading]="st.kind === 'reading'"
                      [class.status-unread]="st.kind === 'unread'">
                      {{ st.label }}
                    </span>
                    @if (chapterUpdates()[item.id]; as upd) {
                      <span class="pill new-chapter-badge">+{{ upd.newCount }} NUEVO</span>
                    }
                    @if (prefetchStatus().active && prefetchStatus().mangaId === item.id) {
                      <span class="pill download-badge">↓ {{ prefetchStatus().percent }}%</span>
                      <div class="progress-bar download-bar">
                        <div class="progress-fill download-fill" [style.width.%]="prefetchStatus().percent"></div>
                      </div>
                    } @else if (st.pct > 0) {
                      <div class="progress-bar">
                        <div
                          class="progress-fill"
                          [class.done]="st.kind === 'done'"
                          [style.width.%]="st.pct">
                        </div>
                      </div>
                    }
                  </div>
                  <div class="card-meta">
                    <div class="card-title" [title]="item.title">{{ item.title }}</div>
                    @if (progressMap()[item.id]; as prog) {
                      <div class="card-sub">
                        {{ prog.chapterTitle }} · {{ st.label }}
                      </div>
                    } @else {
                      <div class="card-sub">Sin leer · {{ item.format.toUpperCase() }}</div>
                    }
                  </div>
                </article>
              }
            </div>
          }
        }

        <!-- EXPLORE SOURCES TAB -->
        @if (tab() === 'explore') {
          <header class="page-header">
            <div>
              <h1>Fuentes</h1>
              <p class="subtitle">Motor modular MangaSource · MangaDex y OPDS</p>
            </div>
            <div class="header-actions">
              <select
                class="input source-select"
                [ngModel]="selectedSourceId()"
                (ngModelChange)="onSelectSource($event)">
                @for (src of sources(); track src.id) {
                  <option [value]="src.id">{{ src.name }} ({{ src.type.toUpperCase() }})</option>
                }
              </select>
              <input
                class="input search-input"
                type="search"
                placeholder="Buscar manga..."
                [ngModel]="searchQuery()"
                (ngModelChange)="searchQuery.set($event)"
                (keyup.enter)="runSearch()" />
              <button class="btn btn-primary" (click)="runSearch()" [disabled]="searching()">
                {{ searching() ? 'Buscando...' : 'Buscar' }}
              </button>
            </div>
          </header>

          @if (searchResults().length === 0 && !searching()) {
            <div class="empty-state">
              <p>Escribe un título o presiona Buscar para ver los populares en la fuente seleccionada.</p>
            </div>
          } @else {
            <div class="manga-grid">
              @for (res of searchResults(); track res.id) {
                <article class="manga-card" (click)="openRemoteManga(res)">
                  <div class="cover-wrap">
                    @if (res.coverUrl) {
                      <img [src]="res.coverUrl" [alt]="res.title" loading="lazy" />
                    } @else {
                      <div class="cover-placeholder">{{ res.sourceType.toUpperCase() }}</div>
                    }
                    <span class="pill cover-badge">{{ res.sourceType }}</span>
                  </div>
                  <div class="card-meta">
                    <div class="card-title" [title]="res.title">{{ res.title }}</div>
                    <div class="card-sub">{{ res.author || res.status || res.sourceType }}</div>
                  </div>
                </article>
              }
            </div>
          }
        }

        <!-- GOOGLE DRIVE TAB -->
        @if (tab() === 'drive') {
          <header class="page-header">
            <div>
              <h1>Google Drive</h1>
              <p class="subtitle">Navega carpetas y lee directo con caché offline automático</p>
            </div>
            <div class="header-actions">
              @if (settings().gdriveConnected) {
                @if (driveImageCount() > 0) {
                  <button class="btn btn-primary" (click)="readCurrentDriveFolder()">
                    ▶ Leer carpeta ({{ driveImageCount() }} págs)
                  </button>
                }
                @if (driveEntries().length > 0 && driveImageCount() === 0) {
                  @if (!driveSelectMode()) {
                    <button class="btn btn-primary" (click)="toggleDriveSelectMode()">
                      ☑ Elegir carpetas
                    </button>
                  } @else {
                    <button class="btn" (click)="toggleSelectAllDrive()">
                      {{ allDriveSelected() ? '☐ Quitar todas' : '☑ Seleccionar todas' }}
                    </button>
                    <button
                      class="btn btn-primary"
                      [disabled]="selectedDriveIds().size === 0 || importingDrive()"
                      (click)="importSelectedDriveEntries()">
                      {{ importingDrive() ? 'Importando...' : '+ Importar (' + selectedDriveIds().size + ')' }}
                    </button>
                    <button class="btn" (click)="toggleDriveSelectMode()">Cancelar</button>
                  }
                }
                @if (currentDriveFolderId() !== 'root') {
                  <button class="btn btn-primary" (click)="useCurrentDriveFolderAsLibrary()" [disabled]="importingDrive()">
                    {{ importingDrive() ? 'Sincronizando...' : '✓ Usar como mi Biblioteca' }}
                  </button>
                }
                <button class="btn" (click)="loadDriveFolder(currentDriveFolderId())">↻ Actualizar</button>
                <button class="btn btn-danger" (click)="disconnectDrive()">Desconectar</button>
              } @else {
                <button class="btn btn-primary" (click)="connectDrive()" [disabled]="connectingDrive()">
                  {{ connectingDrive() ? 'Conectando...' : 'Conectar con Google Drive' }}
                </button>
              }
            </div>
          </header>

          @if (!settings().gdriveConnected) {
            <div class="drive-setup-card">
              <div class="drive-setup-head">
                <h2>Conecta tu Google Drive</h2>
                <p class="subtitle">
                  Inicia sesión con tu cuenta de Google, elige tu carpeta de mangas y lee tus .cbz, .zip, .pdf o imágenes con caché offline.
                </p>
              </div>

              <button class="btn btn-primary drive-cta" (click)="connectDrive()" [disabled]="connectingDrive()">
                {{ connectingDrive() ? 'Esperando permiso en tu navegador...' : 'Conectar con Google Drive' }}
              </button>
            </div>
          } @else {
            <div class="breadcrumbs">
              @if (driveBreadcrumbs().length > 1) {
                <button class="btn" (click)="navigateDriveBack()">← Atrás</button>
              }
              @for (crumb of driveBreadcrumbs(); track crumb.id; let idx = $index) {
                <button class="btn btn-ghost crumb-btn" (click)="navigateBreadcrumb(idx)">
                  {{ crumb.name }}
                </button>
                @if (idx < driveBreadcrumbs().length - 1) {
                  <span class="crumb-sep">/</span>
                }
              }
            </div>

            @if (loadingDrive()) {
              <div class="empty-state loading-state">
                <div class="inline-spinner"></div>
                <p>Cargando carpeta de Google Drive...</p>
              </div>
            } @else if (driveEntries().length === 0) {
              <div class="empty-state">
                <p>Esta carpeta está vacía o requiere reconectar Google Drive para ver subcarpetas.</p>
                <div class="header-actions" style="justify-content: center; margin-top: 10px">
                  <button class="btn" (click)="navigateBreadcrumb(0)">Ir a Mi Unidad</button>
                  <button class="btn btn-primary" (click)="connectDrive()">Reconectar Google Drive</button>
                </div>
              </div>
            } @else {
              <div class="manga-grid">
                @for (entry of driveEntries(); track entry.id) {
                @let isSel = selectedDriveIds().has(entry.id);
                <article
                  class="manga-card"
                  [class.card-selected]="isSel"
                  (click)="driveSelectMode() ? toggleSelectDriveEntry(entry.id) : openDriveEntry(entry)">
                  <div class="cover-wrap">
                    @if (driveEntryPreview(entry); as previewUrl) {
                      <img [src]="previewUrl" [alt]="entry.name" loading="lazy" />
                    } @else {
                      <div class="cover-placeholder">
                        {{ entry.isFolder ? 'CARPETA' : entry.format.toUpperCase() }}
                      </div>
                    }
                    <span class="pill cover-badge">{{ entry.isFolder ? 'DIR' : entry.format }}</span>
                    @if (driveSelectMode()) {
                      <span class="select-check" [class.checked]="isSel">{{ isSel ? '✓' : '' }}</span>
                    } @else if (entry.isCached) {
                      <span class="pill status-badge status-done">Offline</span>
                    }
                    @if (!driveSelectMode()) {
                      <div class="drive-card-overlay" (click)="$event.stopPropagation()">
                        @if (!entry.isFolder && entry.format !== 'image') {
                          <button class="btn mini-card-btn" (click)="pinDriveOffline(entry)" title="Guardar offline">
                            {{ entry.isCached ? '✓' : '↓' }}
                          </button>
                        }
                        <button class="btn mini-card-btn" (click)="saveDriveToLibrary(entry)" title="Añadir a Biblioteca">
                          + Bib
                        </button>
                      </div>
                    }
                  </div>
                  <div class="card-meta">
                    <div class="card-title" [title]="entry.name">{{ entry.name }}</div>
                    <div class="card-sub">{{ driveSelectMode() ? (isSel ? 'Seleccionada' : 'Toca para elegir') : (entry.isFolder ? 'Abrir carpeta' : entry.format.toUpperCase()) }}</div>
                  </div>
                </article>
              }
            </div>
            }

            @if (driveSelectMode()) {
              <div class="floating-select-bar">
                <button class="btn" (click)="toggleSelectAllDrive()">
                  {{ allDriveSelected() ? '☐ Quitar todas' : '☑ Todas (' + driveEntries().length + ')' }}
                </button>
                <button
                  class="btn btn-primary"
                  [disabled]="selectedDriveIds().size === 0 || importingDrive()"
                  (click)="importSelectedDriveEntries()">
                  {{ importingDrive() ? 'Importando...' : '+ Importar (' + selectedDriveIds().size + ')' }}
                </button>
                <button class="btn" (click)="toggleDriveSelectMode()">✕</button>
              </div>
            }
          }
        }

        <!-- SETTINGS TAB -->
        @if (tab() === 'settings') {
          <header class="page-header">
            <div>
              <h1>Ajustes</h1>
              <p class="subtitle">Preferencias de lectura, fuentes OPDS y Google Drive</p>
            </div>
            <button class="btn btn-primary" (click)="persistSettings()">Guardar cambios</button>
          </header>

          <div class="settings-grid">
            <section class="settings-card">
              <h3>Cuenta Ink & Sincronización</h3>
              <p class="card-desc">
                Sincroniza tu biblioteca, progreso de lectura y finalizados entre iPhone, Android y Windows.
              </p>
              <div class="mini-row" style="margin-bottom: 10px">
                <span>
                  Google Drive Sync (<code>ink-sync.json</code>)
                  <small>· {{ settings().gdriveConnected ? 'Activo automáticamente' : 'Conecta Drive para activar' }}</small>
                </span>
                <button class="btn" [disabled]="cloudSync.syncing()" (click)="syncCloudNow()">
                  {{ cloudSync.syncing() ? 'Sincronizando...' : '↻ Sincronizar ahora' }}
                </button>
              </div>
              @if (cloudSync.session(); as sess) {
                <div class="mini-row">
                  <span>Cuenta Ink: <strong>{{ sess.email }}</strong></span>
                  <button class="btn btn-danger" (click)="logoutInkAccount()">Cerrar sesión</button>
                </div>
              } @else {
                <div class="opds-form">
                  <input class="input" type="email" [(ngModel)]="accountEmail" placeholder="Correo electrónico" />
                  <input class="input" type="password" [(ngModel)]="accountPassword" placeholder="Contraseña (mín. 6 caracteres)" />
                  <div class="header-actions">
                    <button class="btn btn-primary" [disabled]="accountBusy()" (click)="loginInkAccount()">Iniciar sesión</button>
                    <button class="btn" [disabled]="accountBusy()" (click)="registerInkAccount()">Crear cuenta</button>
                    <button class="btn btn-ghost" [disabled]="accountBusy()" (click)="recoverInkPassword()">
                      ¿Olvidaste tu contraseña?
                    </button>
                  </div>
                </div>
              }
              @if (cloudSync.lastSyncAt() > 0) {
                <p class="subtitle" style="margin-top: 8px">
                  Última sincronización: {{ formatSyncTime(cloudSync.lastSyncAt()) }}
                </p>
              }
            </section>

            <section class="settings-card">
              <h3>Apariencia y Lectura</h3>
              <label class="field">
                <span>Tema</span>
                <select class="input" [(ngModel)]="settingsForm.theme" (ngModelChange)="applyTheme($event)">
                  <option value="dark">Oscuro (Ink)</option>
                  <option value="amoled">AMOLED Puro (#000)</option>
                  <option value="light">Claro</option>
                  <option value="sepia">Sepia (Papel)</option>
                </select>
              </label>
              <label class="field">
                <span>Modo de lectura por defecto</span>
                <select class="input" [(ngModel)]="settingsForm.defaultReadingMode">
                  <option value="webtoon">Cascada (Webtoon)</option>
                  <option value="rtl">Página a página (Japonés RTL)</option>
                  <option value="ltr">Página a página (Occidental LTR)</option>
                </select>
              </label>
              <label class="field">
                <span>Zoom por defecto</span>
                <select class="input" [(ngModel)]="settingsForm.defaultZoomMode">
                  <option value="fit-width">Ajustar al ancho</option>
                  <option value="fit-height">Ajustar al alto</option>
                  <option value="original">Tamaño original (1:1)</option>
                </select>
              </label>
              <label class="field">
                <span>Idiomas MangaDex (separados por coma)</span>
                <input class="input" [(ngModel)]="mangadexLangInput" placeholder="es, es-la, en" />
              </label>
            </section>

            @if (wails.isDesktop) {
              <section class="settings-card">
                <h3>Google Drive OAuth</h3>
                <p class="card-desc">Opcional: solo si quieres usar tu propio Client ID de Google Cloud Console.</p>
                <label class="field">
                  <span>Client ID</span>
                  <input class="input" [(ngModel)]="settingsForm.gdriveClientId" placeholder="xxxx.apps.googleusercontent.com" />
                </label>
                <label class="field">
                  <span>Client Secret (opcional)</span>
                  <input class="input" type="password" [(ngModel)]="settingsForm.gdriveClientSecret" placeholder="Opcional para PKCE" />
                </label>
              </section>
            }

            <section class="settings-card">
              <h3>Fuentes web personalizadas</h3>
              <p class="card-desc">Agrega o edita cualquier página de mangas compatible (ej. anzmangashd.com, sitios MyMangaReader o Madara).</p>
              <div class="opds-form">
                <input class="input" [(ngModel)]="newCustomSourceName" placeholder="Nombre (ej. AnzMangasHD)" />
                <input class="input" [(ngModel)]="newCustomSourceUrl" placeholder="URL (ej. https://www.anzmangashd.com/)" />
                <div class="header-actions">
                  <button class="btn btn-primary" (click)="addCustomSource()">
                    {{ editingCustomSourceId ? '✓ Guardar cambios' : '+ Añadir fuente web' }}
                  </button>
                  @if (editingCustomSourceId) {
                    <button class="btn" (click)="cancelEditCustomSource()">Cancelar</button>
                  }
                </div>
              </div>
              <div class="mini-list">
                @for (cs of settingsForm.customSources ?? []; track cs.id) {
                  <div class="mini-row">
                    <span>{{ cs.name }} <small>({{ cs.baseUrl }})</small></span>
                    <div class="row-actions">
                      <button class="btn" (click)="editCustomSource(cs)">Editar</button>
                      <button class="btn btn-danger" (click)="removeCustomSource(cs.id)">Quitar</button>
                    </div>
                  </div>
                }
              </div>
            </section>

            <section class="settings-card">
              <h3>Servidores OPDS</h3>
              <div class="opds-form">
                <input class="input" [(ngModel)]="newOpdsName" placeholder="Nombre (ej. Komga / Kavita)" />
                <input class="input" [(ngModel)]="newOpdsUrl" placeholder="URL del feed OPDS (http://.../opds/v1.2/catalog)" />
                <div class="opds-creds">
                  <input class="input" [(ngModel)]="newOpdsUser" placeholder="Usuario (opcional)" />
                  <input class="input" type="password" [(ngModel)]="newOpdsPass" placeholder="Contraseña (opcional)" />
                </div>
                <div class="header-actions">
                  <button class="btn" (click)="addOpds()">
                    {{ editingOpdsId ? '✓ Guardar cambios' : '+ Añadir servidor OPDS' }}
                  </button>
                  @if (editingOpdsId) {
                    <button class="btn" (click)="cancelEditOpds()">Cancelar</button>
                  }
                </div>
              </div>
              <div class="mini-list">
                @for (feed of settingsForm.opdsFeeds; track feed.id) {
                  <div class="mini-row">
                    <span>{{ feed.name }} <small>({{ feed.url }})</small></span>
                    <div class="row-actions">
                      <button class="btn" (click)="editOpds(feed)">Editar</button>
                      <button class="btn btn-danger" (click)="removeOpds(feed.id)">Quitar</button>
                    </div>
                  </div>
                }
              </div>
            </section>

            <section class="settings-card">
              <h3>Carpetas locales & Caché Offline</h3>
              <div class="mini-list">
                @for (folder of settingsForm.localFolders; track folder) {
                  <div class="mini-row">
                    <span class="mono">{{ folder }}</span>
                    <button class="btn btn-danger" (click)="removeLocalFolder(folder)">Quitar</button>
                  </div>
                }
              </div>
              @if (cacheStats(); as st) {
                <div class="cache-box">
                  <span>{{ st.totalFiles }} archivos · {{ formatBytes(st.totalBytes) }}</span>
                  <button class="btn btn-danger" (click)="clearCache()">Limpiar caché</button>
                </div>
              }
            </section>
          </div>
        }
      </main>

      <!-- DETAIL / CHAPTERS DRAWER -->
      @if (selectedManga(); as manga) {
        <div class="modal-backdrop" (click)="closeDetail()">
          <div class="detail-drawer" (click)="$event.stopPropagation()">
            <div class="detail-topbar">
              <button class="btn btn-ghost" (click)="closeDetail()">← Atrás</button>
              <button class="btn btn-ghost" (click)="closeDetail()" title="Cerrar (Esc)">✕</button>
            </div>
            <div class="detail-header">
              <div class="detail-cover">
                @if (manga.coverUrl) {
                  <img [src]="manga.coverUrl" [alt]="manga.title" />
                } @else {
                  <div class="cover-placeholder">{{ manga.format.toUpperCase() }}</div>
                }
              </div>
              <div class="detail-info">
                <span class="pill">{{ manga.sourceType }} · {{ manga.format }}</span>
                <h2>{{ manga.title }}</h2>
                @if (manga.author) {
                  <p class="subtitle">{{ manga.author }}</p>
                }
                @if (manga.description) {
                  <p class="detail-desc">{{ manga.description }}</p>
                }
                <div class="detail-actions">
                  @if (chapters().length > 0) {
                    <button class="btn btn-primary" (click)="startReading(manga)">
                      {{ progressMap()[manga.id] ? 'Continuar leyendo' : 'Empezar a leer' }}
                    </button>
                  }
                  @if (manga.sourceType === 'gdrive' && manga.format === 'folder' && chapters().length > 0) {
                    <button class="btn btn-primary" (click)="splitDriveFolderIntoMangas(manga)">
                      📂 Separar en mangas individuales
                    </button>
                  }
                  @if (getReadStatus(manga).kind !== 'done') {
                    <button class="btn" (click)="markAsFinished(manga)">✓ Finalizado</button>
                  }
                  <button class="btn" (click)="saveToLibrary(manga)">+ Guardar en biblioteca</button>
                  @if (isInLibrary(manga.id)) {
                    <button class="btn btn-danger" (click)="deleteFromLibrary(manga.id)">Quitar</button>
                  }
                </div>
              </div>
            </div>

            <div class="chapters-section">
              <h3>Capítulos ({{ chapters().length }})</h3>
              @if (loadingChapters()) {
                <div class="loading-state">
                  <div class="inline-spinner"></div>
                  <p class="subtitle">Cargando capítulos desde Google Drive...</p>
                </div>
              } @else {
                <div class="list-stack">
                  @for (ch of chapters(); track ch.id) {
                    <div class="list-row clickable chapter-row" (click)="openChapter(manga, ch)">
                      <div class="chapter-row-top">
                        <span class="row-title">{{ ch.title }}</span>
                        <span class="subtitle chapter-fmt">
                          {{ ch.pageCount > 0 ? ch.pageCount + ' págs' : ch.format.toUpperCase() }}
                        </span>
                      </div>
                      @if (getChapterBadge(ch) || ch.language || ch.isOffline) {
                        <div class="chapter-badges">
                          @if (getChapterBadge(ch); as cb) {
                            <span class="pill" [class.offline-pill]="cb.done">{{ cb.label }}</span>
                          }
                          @if (ch.language) {
                            <span class="pill">{{ ch.language }}</span>
                          }
                          @if (ch.isOffline) {
                            <span class="pill offline-pill">Offline</span>
                          }
                        </div>
                      }
                    </div>
                  }
                </div>
              }
            </div>
          </div>
        </div>
      }

      <!-- PASSWORD RECOVERY MODAL -->
      @if (cloudSync.recoveryToken()) {
        <div class="modal-backdrop">
          <div class="settings-card recovery-modal" (click)="$event.stopPropagation()">
            <h3>Restablecer contraseña</h3>
            <p class="card-desc">Ingresa una nueva contraseña para tu Cuenta Ink (mínimo 6 caracteres).</p>
            <input class="input" type="password" [(ngModel)]="newRecoveryPassword" placeholder="Nueva contraseña" />
            <input class="input" type="password" [(ngModel)]="confirmRecoveryPassword" placeholder="Confirmar nueva contraseña" />
            <div class="header-actions">
              <button class="btn btn-primary" [disabled]="accountBusy()" (click)="submitNewPassword()">
                Guardar nueva contraseña
              </button>
              <button class="btn" (click)="cloudSync.cancelPasswordReset()">Cancelar</button>
            </div>
          </div>
        </div>
      }

      <!-- READER OVERLAY -->
      @if (activeReader(); as reader) {
        <ink-reader
          [manga]="reader.manga"
          [chapter]="reader.chapter"
          [chapters]="chapters()"
          [defaultReadingMode]="settings().defaultReadingMode"
          [defaultZoomMode]="settings().defaultZoomMode"
          (chapterSelected)="openChapter(reader.manga, $event)"
          (closed)="onReaderClosed()">
        </ink-reader>
      }
    </div>
  `,
  styles: [`
    .app-layout {
      display: grid;
      grid-template-columns: 220px 1fr;
      height: 100vh;
      background: var(--bg);
    }

    .sidebar {
      border-right: 1px solid var(--border);
      background: var(--surface);
      display: flex;
      flex-direction: column;
      padding: 20px 14px;
      gap: 20px;
    }

    .brand {
      display: flex;
      align-items: center;
      gap: 10px;
      padding: 4px 10px;
    }

    .brand-logo {
      width: 28px;
      height: 28px;
      border-radius: 8px;
      object-fit: cover;
      border: 1px solid var(--border);
    }

    .empty-logo {
      width: 64px;
      height: 64px;
      border-radius: 16px;
      border: 1px solid var(--border);
    }

    .continue-section {
      margin-bottom: 26px;
    }

    .stats-strip {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      padding: 9px 14px;
      margin-bottom: 14px;
      border-radius: 12px;
      background: var(--surface);
      border: 1px solid var(--border);
      font-size: 12px;
      color: var(--text-muted);
    }

    .stats-strip strong {
      color: var(--text);
    }

    .hero-card {
      position: relative;
      overflow: hidden;
      border-radius: 18px;
      border: 1px solid var(--border);
      margin-bottom: 20px;
      cursor: pointer;
      background: var(--surface);
    }

    .hero-bg {
      position: absolute;
      inset: 0;
      width: 100%;
      height: 100%;
      object-fit: cover;
      filter: blur(22px) saturate(1.2);
      transform: scale(1.15);
      opacity: 0.45;
    }

    .hero-scrim {
      position: absolute;
      inset: 0;
      background: linear-gradient(90deg, rgba(10, 10, 10, 0.9) 0%, rgba(10, 10, 10, 0.72) 100%);
    }

    .hero-content {
      position: relative;
      z-index: 1;
      display: flex;
      align-items: center;
      gap: 16px;
      padding: 16px;
    }

    .hero-thumb {
      width: 68px;
      height: 100px;
      border-radius: 10px;
      overflow: hidden;
      flex-shrink: 0;
      background: var(--bg);
      border: 1px solid rgba(255, 255, 255, 0.14);
    }

    .hero-thumb img {
      width: 100%;
      height: 100%;
      object-fit: cover;
    }

    .hero-info {
      flex: 1;
      min-width: 0;
      display: flex;
      flex-direction: column;
      gap: 4px;
    }

    .hero-eyebrow {
      font-size: 10px;
      font-weight: 700;
      letter-spacing: 0.08em;
      color: #a3a3a3;
    }

    .hero-title {
      font-size: 17px;
      font-weight: 700;
      color: #ffffff;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .hero-sub {
      font-size: 12px;
      color: #d4d4d4;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .hero-cta {
      flex-shrink: 0;
    }

    .sync-banner {
      margin-bottom: 18px;
      padding: 10px 14px;
      border-radius: 12px;
      background: var(--surface);
      border: 1px solid var(--border);
      display: flex;
      flex-direction: column;
      gap: 6px;
      font-size: 12px;
    }

    .sync-banner.sync-done {
      border-color: rgba(34, 197, 94, 0.45);
      color: var(--success);
    }

    .sync-row {
      display: flex;
      justify-content: space-between;
      font-weight: 500;
    }

    .sync-track {
      height: 4px;
      border-radius: 999px;
      background: var(--border);
      overflow: hidden;
    }

    .sync-fill {
      height: 100%;
      background: var(--accent);
      transition: width 0.25s ease;
    }

    .sync-banner.sync-done .sync-fill {
      background: var(--success);
    }

    .section-label {
      font-size: 11px;
      font-weight: 600;
      letter-spacing: 0.08em;
      text-transform: uppercase;
      color: var(--text-muted);
      margin-bottom: 10px;
    }

    .continue-row {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(260px, 1fr));
      gap: 12px;
    }

    .continue-card {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 10px;
      border-radius: 14px;
      background: var(--surface);
      border: 1px solid var(--border);
      cursor: pointer;
      transition: transform 0.16s ease, border-color 0.16s ease, box-shadow 0.16s ease;
    }

    .continue-card:hover {
      transform: translateY(-2px);
      border-color: var(--text-muted);
      box-shadow: 0 10px 26px rgba(0, 0, 0, 0.25);
    }

    .continue-thumb {
      width: 46px;
      height: 66px;
      border-radius: 8px;
      overflow: hidden;
      background: var(--bg);
      border: 1px solid var(--border);
      flex-shrink: 0;
    }

    .continue-thumb img {
      width: 100%;
      height: 100%;
      object-fit: cover;
      display: block;
    }

    .continue-info {
      flex: 1;
      min-width: 0;
      display: flex;
      flex-direction: column;
      gap: 4px;
    }

    .continue-title {
      font-size: 13px;
      font-weight: 600;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .continue-sub {
      font-size: 11px;
      color: var(--text-muted);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .continue-progress-row {
      display: flex;
      align-items: center;
      gap: 8px;
      margin-top: 2px;
    }

    .continue-bar {
      flex: 1;
      height: 3px;
      border-radius: 999px;
      background: var(--border);
      overflow: hidden;
    }

    .continue-fill {
      height: 100%;
      background: var(--accent);
    }

    .continue-pct {
      font-size: 11px;
      font-variant-numeric: tabular-nums;
      color: var(--text-muted);
    }

    .brand-name {
      font-size: 18px;
      font-weight: 700;
      letter-spacing: -0.03em;
    }

    .nav {
      display: flex;
      flex-direction: column;
      gap: 4px;
      flex: 1;
    }

    .nav button {
      text-align: left;
      padding: 10px 12px;
      border-radius: 10px;
      border: none;
      background: transparent;
      color: var(--text-muted);
      font-size: 14px;
      font-weight: 500;
      cursor: pointer;
      transition: background 0.15s ease, color 0.15s ease;
    }

    .nav button:hover {
      background: var(--surface-hover);
      color: var(--text);
    }

    .nav button.active {
      background: var(--accent);
      color: var(--accent-text);
    }

    .theme-btn {
      width: 100%;
      justify-content: center;
    }

    .sidebar-footer {
      display: flex;
      flex-direction: column;
      gap: 8px;
    }

    .prefetch-pill {
      display: flex;
      align-items: center;
      gap: 6px;
      padding: 7px 10px;
      border-radius: 10px;
      background: var(--bg);
      border: 1px solid var(--border);
      font-size: 11px;
      color: var(--text-muted);
    }

    .prefetch-dot {
      width: 6px;
      height: 6px;
      border-radius: 50%;
      background: var(--success);
      flex-shrink: 0;
    }

    .prefetch-text {
      flex: 1;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .prefetch-count {
      font-variant-numeric: tabular-nums;
      font-weight: 600;
      color: var(--text);
    }

    .content {
      overflow-y: auto;
      padding: 28px 32px;
      position: relative;
    }

    .page-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
      margin-bottom: 24px;
      flex-wrap: wrap;
    }

    .page-header h1 {
      font-size: 24px;
      font-weight: 700;
      letter-spacing: -0.02em;
    }

    .subtitle {
      font-size: 13px;
      color: var(--text-muted);
      margin-top: 2px;
    }

    .header-actions {
      display: flex;
      align-items: center;
      gap: 8px;
      flex-wrap: wrap;
    }

    .search-input {
      width: 220px;
      border-radius: 999px;
      padding-left: 14px;
      padding-right: 14px;
    }

    .source-select {
      width: 200px;
    }

    .manga-grid {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(156px, 1fr));
      gap: 22px 18px;
    }

    .manga-card {
      cursor: pointer;
      display: flex;
      flex-direction: column;
      gap: 8px;
      transition: transform 0.18s ease;
    }

    .manga-card:hover {
      transform: translateY(-3px);
    }

    .cover-wrap {
      position: relative;
      aspect-ratio: 2 / 3;
      border-radius: 14px;
      overflow: hidden;
      background: var(--surface);
      border: 1px solid var(--border);
      transition: box-shadow 0.2s ease, border-color 0.2s ease;
    }

    .manga-card:hover .cover-wrap {
      border-color: rgba(255, 255, 255, 0.2);
      box-shadow: 0 12px 28px rgba(0, 0, 0, 0.35);
    }

    .cover-wrap img {
      width: 100%;
      height: 100%;
      object-fit: cover;
      display: block;
    }

    .cover-placeholder {
      width: 100%;
      height: 100%;
      display: flex;
      align-items: center;
      justify-content: center;
      font-size: 13px;
      font-weight: 700;
      letter-spacing: 0.08em;
      color: var(--text-muted);
    }

    .cover-badge {
      position: absolute;
      top: 8px;
      left: 8px;
      background: rgba(10, 10, 10, 0.68);
      backdrop-filter: blur(10px);
      color: #f5f5f5;
      font-size: 9px;
      letter-spacing: 0.06em;
    }

    .status-badge {
      position: absolute;
      top: 8px;
      right: 8px;
      background: rgba(10, 10, 10, 0.68);
      backdrop-filter: blur(10px);
      color: #d4d4d4;
      font-size: 9px;
      letter-spacing: 0.04em;
    }

    .status-badge.status-reading {
      color: var(--text);
    }

    .status-badge.status-done {
      background: rgba(34, 197, 94, 0.9);
      color: #052e16;
    }

    .new-chapter-badge {
      position: absolute;
      left: 8px;
      bottom: 10px;
      background: #2563eb;
      color: #ffffff;
    }

    .status-filter {
      display: inline-flex;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 2px;
    }

    .status-filter button {
      border: none;
      background: transparent;
      color: var(--text-muted);
      padding: 6px 10px;
      border-radius: 8px;
      font-size: 12px;
      font-weight: 500;
      cursor: pointer;
    }

    .status-filter button.active {
      background: var(--accent);
      color: var(--accent-text);
    }

    .progress-bar {
      position: absolute;
      left: 0;
      right: 0;
      bottom: 0;
      height: 3px;
      background: rgba(255, 255, 255, 0.15);
    }

    .progress-fill {
      height: 100%;
      background: var(--accent);
    }

    .progress-fill.done {
      background: var(--success);
    }

    .download-badge {
      position: absolute;
      right: 8px;
      bottom: 10px;
      background: rgba(37, 99, 235, 0.92);
      color: #ffffff;
      font-variant-numeric: tabular-nums;
    }

    .download-bar {
      height: 4px;
    }

    .download-fill {
      background: #3b82f6;
      transition: width 0.2s ease;
    }

    .drive-card-overlay {
      position: absolute;
      right: 8px;
      bottom: 8px;
      display: flex;
      gap: 4px;
      opacity: 0;
      transition: opacity 0.15s ease;
    }

    .manga-card:hover .drive-card-overlay {
      opacity: 1;
    }

    .card-selected .cover-wrap {
      border-color: var(--accent);
      box-shadow: 0 0 0 2px var(--accent);
    }

    .select-check {
      position: absolute;
      top: 8px;
      right: 8px;
      width: 24px;
      height: 24px;
      border-radius: 50%;
      border: 2px solid rgba(255, 255, 255, 0.75);
      background: rgba(10, 10, 10, 0.72);
      color: var(--accent-text);
      display: flex;
      align-items: center;
      justify-content: center;
      font-size: 13px;
      font-weight: 700;
    }

    .select-check.checked {
      background: var(--accent);
      border-color: var(--accent);
    }

    .floating-select-bar {
      position: sticky;
      bottom: 14px;
      margin: 18px auto 0;
      width: fit-content;
      max-width: 100%;
      z-index: 30;
      display: flex;
      align-items: center;
      gap: 8px;
      padding: 10px 14px;
      border-radius: 14px;
      background: var(--overlay);
      backdrop-filter: blur(16px);
      border: 1px solid var(--border);
      box-shadow: 0 12px 32px rgba(0, 0, 0, 0.45);
    }

    .mini-card-btn {
      padding: 4px 8px;
      font-size: 11px;
      background: var(--overlay);
      backdrop-filter: blur(8px);
    }

    .card-title {
      font-size: 13px;
      font-weight: 600;
      line-height: 1.3;
      display: -webkit-box;
      -webkit-line-clamp: 2;
      -webkit-box-orient: vertical;
      overflow: hidden;
    }

    .card-sub {
      font-size: 11px;
      color: var(--text-muted);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .empty-state {
      max-width: 440px;
      margin: 80px auto;
      text-align: center;
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 12px;
      color: var(--text-muted);
    }

    .empty-mark {
      font-size: 36px;
      font-weight: 800;
      color: var(--text);
      letter-spacing: -0.04em;
    }

    .empty-state h2 {
      color: var(--text);
      font-size: 18px;
    }

    .empty-actions {
      display: flex;
      gap: 10px;
      margin-top: 8px;
    }

    .drive-setup-card {
      max-width: 560px;
      margin: 48px auto;
      padding: 28px;
      border-radius: 16px;
      background: var(--surface);
      border: 1px solid var(--border);
      display: flex;
      flex-direction: column;
      gap: 18px;
    }

    .drive-setup-head h2 {
      font-size: 20px;
      margin-bottom: 6px;
    }

    .drive-cta {
      justify-content: center;
      padding: 12px 16px;
      font-size: 14px;
    }

    .drive-quick-actions {
      display: flex;
      flex-wrap: wrap;
      gap: 10px;
    }

    .drive-steps {
      display: flex;
      flex-direction: column;
      gap: 6px;
      padding: 12px 14px;
      border-radius: 10px;
      background: var(--bg);
      border: 1px solid var(--border);
      font-size: 12px;
      color: var(--text-muted);
      line-height: 1.5;
    }

    .drive-manual summary {
      font-size: 12px;
      color: var(--text-muted);
      cursor: pointer;
    }

    .drive-manual-row {
      display: flex;
      gap: 8px;
      margin-top: 10px;
    }

    .breadcrumbs {
      display: flex;
      align-items: center;
      gap: 4px;
      margin-bottom: 14px;
      flex-wrap: wrap;
    }

    .crumb-sep {
      color: var(--text-muted);
    }

    .list-stack {
      display: flex;
      flex-direction: column;
      gap: 6px;
    }

    .list-row {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 12px;
      padding: 12px 14px;
      border-radius: 12px;
      background: var(--surface);
      border: 1px solid var(--border);
    }

    .list-row.clickable {
      cursor: pointer;
    }

    .list-row.clickable:hover,
    .row-main:hover .row-title {
      border-color: var(--text-muted);
    }

    .row-main {
      display: flex;
      align-items: center;
      gap: 10px;
      min-width: 0;
      flex: 1;
      cursor: pointer;
    }

    .row-title {
      font-size: 13px;
      font-weight: 500;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .row-actions {
      display: flex;
      gap: 8px;
    }

    .offline-pill {
      color: var(--success);
    }

    .loading-state {
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      gap: 12px;
      padding: 28px 16px;
    }

    .inline-spinner {
      width: 26px;
      height: 26px;
      border-radius: 50%;
      border: 2.5px solid var(--border);
      border-top-color: var(--accent);
      animation: ink-spin 0.7s linear infinite;
    }

    @keyframes ink-spin {
      to { transform: rotate(360deg); }
    }

    .chapter-row {
      flex-direction: column;
      align-items: stretch;
      gap: 6px;
    }

    .chapter-row-top {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 10px;
      min-width: 0;
    }

    .chapter-fmt {
      flex-shrink: 0;
      font-size: 11px;
    }

    .chapter-badges {
      display: flex;
      align-items: center;
      flex-wrap: wrap;
      gap: 6px;
    }

    .settings-grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
      gap: 18px;
    }

    .settings-card {
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 14px;
      padding: 18px;
      display: flex;
      flex-direction: column;
      gap: 12px;
    }

    .settings-card h3 {
      font-size: 15px;
      font-weight: 600;
    }

    .card-desc {
      font-size: 12px;
      color: var(--text-muted);
    }

    .field {
      display: flex;
      flex-direction: column;
      gap: 6px;
      font-size: 12px;
      color: var(--text-muted);
    }

    .opds-form {
      display: flex;
      flex-direction: column;
      gap: 8px;
    }

    .opds-creds {
      display: grid;
      grid-template-columns: 1fr 1fr;
      gap: 8px;
    }

    .mini-list {
      display: flex;
      flex-direction: column;
      gap: 8px;
    }

    .mini-row {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 8px;
      font-size: 12px;
      padding: 8px 10px;
      border-radius: 8px;
      background: var(--bg);
      border: 1px solid var(--border);
    }

    .mono {
      font-family: ui-monospace, Consolas, monospace;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .cache-box {
      display: flex;
      align-items: center;
      justify-content: space-between;
      padding-top: 8px;
      border-top: 1px solid var(--border);
      font-size: 12px;
      color: var(--text-muted);
    }

    .modal-backdrop {
      position: fixed;
      inset: 0;
      background: rgba(0, 0, 0, 0.65);
      backdrop-filter: blur(4px);
      display: flex;
      justify-content: flex-end;
      z-index: 40;
    }

    .recovery-modal {
      margin: auto;
      width: min(380px, calc(100vw - 32px));
    }

    .detail-drawer {
      width: min(560px, 92vw);
      height: 100%;
      background: var(--bg);
      border-left: 1px solid var(--border);
      padding: 24px;
      overflow-y: auto;
      display: flex;
      flex-direction: column;
      gap: 22px;
    }

    .detail-header {
      display: grid;
      grid-template-columns: 130px 1fr;
      gap: 18px;
    }

    .detail-topbar {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin: -8px -8px -6px -8px;
    }

    .detail-cover {
      aspect-ratio: 2 / 3;
      border-radius: 10px;
      overflow: hidden;
      background: var(--surface);
      border: 1px solid var(--border);
    }

    .detail-cover img {
      width: 100%;
      height: 100%;
      object-fit: cover;
    }

    .detail-info {
      display: flex;
      flex-direction: column;
      gap: 8px;
    }

    .detail-desc {
      font-size: 12px;
      color: var(--text-muted);
      line-height: 1.5;
      max-height: 96px;
      overflow-y: auto;
    }

    .detail-actions {
      display: flex;
      flex-wrap: wrap;
      gap: 8px;
      margin-top: 6px;
    }

    .chapters-section h3 {
      font-size: 14px;
      margin-bottom: 10px;
    }

    .toast {
      position: fixed;
      bottom: 20px;
      right: 24px;
      z-index: 80;
      padding: 10px 16px;
      border-radius: 10px;
      background: var(--accent);
      color: var(--accent-text);
      font-size: 13px;
      font-weight: 500;
      box-shadow: 0 8px 24px rgba(0, 0, 0, 0.35);
    }

    /* Mobile / iOS PWA Responsive Layout */
    @media (max-width: 768px) {
      .app-layout {
        grid-template-columns: 1fr;
        grid-template-rows: 1fr auto;
        height: 100dvh;
      }

      .sidebar {
        order: 2;
        flex-direction: row;
        align-items: center;
        justify-content: space-between;
        border-right: none;
        border-top: 1px solid var(--border);
        padding: 8px 10px calc(8px + env(safe-area-inset-bottom));
        gap: 6px;
      }

      .brand,
      .sidebar-footer {
        display: none;
      }

      .nav {
        flex-direction: row;
        justify-content: space-around;
        width: 100%;
      }

      .nav button {
        flex: 1;
        text-align: center;
        padding: 10px 6px;
        font-size: 12px;
      }

      .content {
        order: 1;
        padding: calc(16px + env(safe-area-inset-top)) 14px 24px;
      }

      .page-header h1 {
        font-size: 20px;
      }

      .search-input,
      .source-select {
        width: 100%;
      }

      .manga-grid {
        grid-template-columns: repeat(auto-fill, minmax(126px, 1fr));
        gap: 14px 12px;
      }

      .detail-drawer {
        width: 100vw;
        padding: calc(16px + env(safe-area-inset-top)) 16px calc(20px + env(safe-area-inset-bottom));
      }

      .detail-header {
        grid-template-columns: 96px 1fr;
        gap: 14px;
      }

      .toast {
        left: 16px;
        right: 16px;
        bottom: calc(74px + env(safe-area-inset-bottom));
        text-align: center;
      }
    }
  `],
})
export class AppComponent implements OnInit {
  readonly tab = signal<Tab>('library');
  readonly toast = signal('');

  readonly settings = signal<AppSettings>({
    theme: 'dark',
    defaultReadingMode: 'webtoon',
    defaultZoomMode: 'fit-width',
    localFolders: [],
    gdriveClientId: '',
    gdriveClientSecret: '',
    gdriveConnected: false,
    mangadexLanguages: ['es', 'es-la', 'en'],
    opdsFeeds: [],
  });

  settingsForm: AppSettings = structuredClone(this.settings());
  mangadexLangInput = 'es, es-la, en';
  newOpdsName = '';
  newOpdsUrl = '';
  newOpdsUser = '';
  newOpdsPass = '';
  editingOpdsId = '';
  newCustomSourceName = '';
  newCustomSourceUrl = '';
  editingCustomSourceId = '';
  accountEmail = '';
  accountPassword = '';
  newRecoveryPassword = '';
  confirmRecoveryPassword = '';
  readonly accountBusy = signal(false);

  readonly library = signal<LibraryItem[]>([]);
  readonly libraryFilter = signal('');
  readonly statusFilter = signal<'all' | 'reading' | 'unread' | 'done'>('all');
  readonly progressMap = signal<Record<string, ReadingProgress>>({});
  readonly chapterUpdates = signal<Record<string, ChapterUpdate>>({});
  readonly checkingUpdates = signal(false);
  readonly prefetchStatus = signal<{ active: boolean; mangaId: string; current: string; percent: number; remaining: number }>({
    active: false,
    mangaId: '',
    current: '',
    percent: 0,
    remaining: 0,
  });
  readonly syncBanner = signal<{ visible: boolean; done: boolean; label: string; percent: number }>({
    visible: false,
    done: false,
    label: '',
    percent: 0,
  });
  readonly cacheStats = signal<CacheStats | null>(null);

  readonly sources = signal<SourceInfo[]>([]);
  readonly selectedSourceId = signal('mangadex');
  readonly searchQuery = signal('');
  readonly searching = signal(false);
  readonly searchResults = signal<MangaSearchResult[]>([]);

  readonly driveBreadcrumbs = signal<{ id: string; name: string }[]>([{ id: 'root', name: 'Mi Unidad' }]);
  readonly driveEntries = signal<DriveEntry[]>([]);
  readonly connectingDrive = signal(false);
  readonly loadingDrive = signal(false);
  readonly importingDrive = signal(false);
  readonly driveSelectMode = signal(false);
  readonly selectedDriveIds = signal<Set<string>>(new Set());
  readonly driveImageCount = computed(() => this.driveEntries().filter((e) => e.format === 'image').length);
  readonly allDriveSelected = computed(
    () => this.driveEntries().length > 0 && this.selectedDriveIds().size === this.driveEntries().length,
  );

  readonly selectedManga = signal<LibraryItem | null>(null);
  readonly chapters = signal<Chapter[]>([]);
  readonly chapterProgressMap = signal<Record<string, ReadingProgress>>({});
  readonly loadingChapters = signal(false);
  readonly activeReader = signal<{ manga: LibraryItem; chapter: Chapter } | null>(null);

  readonly readingStats = computed(() => {
    const progs = Object.values(this.progressMap());
    const totalRead = progs.length;
    const doneMangas = this.library().filter((i) => this.getReadStatus(i).kind === 'done').length;
    const days = Array.from(
      new Set(
        progs
          .filter((p) => p.updatedAt > 0)
          .map((p) => Math.floor((p.updatedAt > 1e10 ? p.updatedAt / 1000 : p.updatedAt) / 86400)),
      ),
    ).sort((a, b) => b - a);
    let streak = 0;
    if (days.length > 0) {
      const today = Math.floor(Date.now() / 86400000);
      let expected = days[0] >= today - 1 ? days[0] : -1;
      for (const d of days) {
        if (d === expected) {
          streak++;
          expected--;
        } else break;
      }
    }
    return { totalRead, doneMangas, streak };
  });

  readonly continueReading = computed(() =>
    this.library()
      .filter((i) => this.getReadStatus(i).kind === 'reading')
      .slice(0, 3),
  );

  readonly filteredLibrary = computed(() => {
    const q = this.libraryFilter().trim().toLowerCase();
    const sf = this.statusFilter();
    return this.library().filter((i) => {
      if (q && !i.title.toLowerCase().includes(q)) return false;
      if (sf !== 'all' && this.getReadStatus(i).kind !== sf) return false;
      return true;
    });
  });

  getReadStatus(item: LibraryItem): { label: string; kind: 'unread' | 'reading' | 'done'; pct: number } {
    const prog = this.progressMap()[item.id];
    if (!prog || prog.totalPages <= 0) {
      return { label: 'Sin leer', kind: 'unread', pct: 0 };
    }
    const rawPct = Math.round(((prog.pageIndex + 1) / prog.totalPages) * 100);
    const pct = Math.min(100, Math.max(1, rawPct));
    const chapterDone = prog.pageIndex + 1 >= prog.totalPages || pct >= 100;
    if (chapterDone) {
      const hasMoreChapters =
        !!prog.totalChapters &&
        prog.totalChapters > 1 &&
        prog.chapterIndex !== undefined &&
        prog.chapterIndex + 1 < prog.totalChapters;
      if (hasMoreChapters) {
        const doneCount = (prog.chapterIndex ?? 0) + 1;
        const overallPct = Math.min(99, Math.max(1, Math.round((doneCount / prog.totalChapters!) * 100)));
        return { label: `${doneCount}/${prog.totalChapters} · Leído`, kind: 'reading', pct: overallPct };
      }
      return { label: '✓ Finalizado', kind: 'done', pct: 100 };
    }
    return { label: `${pct}%`, kind: 'reading', pct };
  }

  getChapterBadge(ch: Chapter): { label: string; done: boolean } | null {
    const prog = this.chapterProgressMap()[ch.id];
    if (!prog || prog.totalPages <= 0) return null;
    if (prog.pageIndex + 1 >= prog.totalPages) {
      return { label: '✓ Leído', done: true };
    }
    const pct = Math.min(99, Math.max(1, Math.round(((prog.pageIndex + 1) / prog.totalPages) * 100)));
    return { label: `${pct}%`, done: false };
  }

  private async refreshChapterProgress(mangaId: string, list: Chapter[]): Promise<void> {
    const map: Record<string, ReadingProgress> = {};
    await Promise.all(
      list.map(async (ch) => {
        const p = await this.wails.getChapterProgress(mangaId, ch.id).catch(() => null);
        if (p) map[ch.id] = p;
      }),
    );
    this.chapterProgressMap.set(map);
  }

  async markAsFinished(manga: LibraryItem): Promise<void> {
    const chs = this.chapters();
    const lastCh = chs[chs.length - 1];
    await this.wails.saveProgress({
      mangaId: manga.id,
      chapterId: lastCh?.id ?? manga.id,
      chapterTitle: lastCh?.title ?? manga.title,
      pageIndex: Math.max(0, (lastCh?.pageCount || 1) - 1),
      totalPages: Math.max(1, lastCh?.pageCount || 1),
      scrollPercent: 1,
      readingMode: this.settings().defaultReadingMode,
      zoomMode: this.settings().defaultZoomMode,
      updatedAt: Math.floor(Date.now() / 1000),
      chapterIndex: Math.max(0, chs.length - 1),
      totalChapters: Math.max(1, chs.length),
    });
    this.progressMap.set(await this.wails.getLatestProgressMap().catch(() => ({})));
    this.notify(`"${manga.title}" marcado como finalizado`);
    void this.syncCloudNow(true);
  }

  constructor(
    public wails: WailsService,
    public cloudSync: CloudSyncService,
    private zone: NgZone,
  ) {}

  async ngOnInit(): Promise<void> {
    await this.bootstrap();
    const rt = (window as unknown as { runtime?: { EventsOn?: (ev: string, cb: (...args: unknown[]) => void) => void } }).runtime;
    window.addEventListener('ink:library-updated', () => {
      this.zone.run(() => {
        void this.wails.getLibrary().then((lib) => this.library.set(lib ?? [])).catch(() => {});
      });
    });
    window.addEventListener('ink:import-progress', (ev: Event) => {
      const detail = (ev as CustomEvent<{ visible: boolean; done: boolean; label: string; percent: number }>).detail;
      if (!detail) return;
      this.zone.run(() => {
        this.syncBanner.set(detail);
        if (detail.done) {
          setTimeout(() => {
            if (this.syncBanner().done) {
              this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 });
            }
          }, 3200);
        }
      });
    });
    rt?.EventsOn?.('library:updated', () => {
      this.zone.run(() => {
        void this.wails.getLibrary().then((lib) => this.library.set(lib ?? [])).catch(() => {});
      });
    });
    rt?.EventsOn?.('chapters:updates', (updates: unknown) => {
      this.zone.run(() => {
        const list = (updates as ChapterUpdate[]) ?? [];
        void this.wails.getChapterUpdates().then((m) => this.chapterUpdates.set(m ?? {})).catch(() => {});
        if (list.length > 0) {
          const msg = list.length === 1
            ? `Nuevo capítulo: ${list[0].mangaTitle} (${list[0].latestChapter})`
            : `¡${list.length} mangas tienen capítulos nuevos!`;
          this.notify(msg);
        }
      });
    });
    rt?.EventsOn?.('prefetch:status', (status: unknown) => {
      this.zone.run(() => {
        const st = status as { active: boolean; mangaId: string; current: string; percent: number; remaining: number };
        if (st) this.prefetchStatus.set(st);
      });
    });
  }

  private async bootstrap(): Promise<void> {
    try {
      const [s, lib, prog, srcs, upd] = await Promise.all([
        this.wails.getSettings(),
        this.wails.getLibrary(),
        this.wails.getLatestProgressMap(),
        this.wails.listSources(),
        this.wails.getChapterUpdates().catch(() => ({})),
      ]);
      this.settings.set(s);
      this.settingsForm = structuredClone(s);
      this.mangadexLangInput = (s.mangadexLanguages ?? ['es', 'es-la', 'en']).join(', ');
      this.applyTheme(s.theme);
      this.library.set(lib ?? []);
      this.progressMap.set(prog ?? {});
      this.chapterUpdates.set(upd ?? {});
      this.sources.set(srcs ?? []);
      if (srcs?.length) {
        this.selectedSourceId.set(srcs[0].id);
      }
      if (s.gdriveConnected && s.gdriveRootFolderId && s.gdriveRootFolderId !== 'root') {
        this.syncBanner.set({
          visible: true,
          done: false,
          label: `Sincronizando carpeta "${s.gdriveRootFolderName || 'Google Drive'}"...`,
          percent: 15,
        });
        void this.wails
          .scanLocalLibrary()
          .then((items) => {
            if (items) this.library.set(items);
            if (this.wails.isDesktop) {
              this.syncBanner.set({ visible: true, done: true, label: '✓ Carpetas sincronizadas', percent: 100 });
              setTimeout(() => this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 }), 3000);
            }
          })
          .catch(() => {
            this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 });
          });
      }
      if (s.gdriveConnected || this.cloudSync.session()) {
        void this.syncCloudNow(true);
      }
    } catch {
      // Running outside Wails runtime (e.g. ng serve preview)
    }
  }

  async checkNewChapters(): Promise<void> {
    this.checkingUpdates.set(true);
    try {
      const updates = await this.wails.checkForNewChapters();
      this.chapterUpdates.set(await this.wails.getChapterUpdates().catch(() => ({})));
      if (updates?.length) {
        this.notify(`¡${updates.length} manga(s) con capítulos nuevos!`);
      } else {
        this.notify('Todo al día — sin capítulos nuevos');
      }
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.checkingUpdates.set(false);
    }
  }

  notify(msg: string): void {
    this.toast.set(msg);
    setTimeout(() => {
      if (this.toast() === msg) this.toast.set('');
    }, 2600);
  }

  applyTheme(theme: AppSettings['theme']): void {
    document.documentElement.setAttribute('data-theme', theme);
  }

  async toggleTheme(): Promise<void> {
    const order: AppSettings['theme'][] = ['dark', 'amoled', 'light', 'sepia'];
    const idx = order.indexOf(this.settings().theme);
    const next = order[(idx + 1) % order.length];
    this.applyTheme(next);
    this.settingsForm.theme = next;
    await this.persistSettings(false);
  }

  async switchTab(next: Tab): Promise<void> {
    this.tab.set(next);
    if (next === 'settings') {
      this.cacheStats.set(await this.wails.getCacheStats().catch(() => null));
    } else if (next === 'drive' && this.settings().gdriveConnected && this.driveEntries().length === 0) {
      const rootId = this.settings().gdriveRootFolderId || 'root';
      const rootName = this.settings().gdriveRootFolderName || 'Mi Unidad';
      this.driveBreadcrumbs.set(
        rootId === 'root'
          ? [{ id: 'root', name: 'Mi Unidad' }]
          : [{ id: 'root', name: 'Mi Unidad' }, { id: rootId, name: rootName }],
      );
      await this.loadDriveFolder(rootId);
    } else if (next === 'explore' && this.searchResults().length === 0) {
      await this.runSearch();
    }
  }

  // ---------- Local Library ----------

  async addLocalFolder(): Promise<void> {
    try {
      const items = await this.wails.pickAndAddLocalFolder();
      this.library.set(items ?? []);
      const s = await this.wails.getSettings();
      this.settings.set(s);
      this.settingsForm = structuredClone(s);
      this.notify('Carpeta local escaneada');
    } catch (e) {
      this.notify(String(e));
    }
  }

  async openLocalFile(): Promise<void> {
    try {
      const item = await this.wails.pickLocalFile();
      if (!item) return;
      this.library.set(await this.wails.getLibrary());
      await this.openMangaDetail(item);
    } catch (e) {
      this.notify(String(e));
    }
  }

  async rescanLocal(): Promise<void> {
    const before = this.library().length;
    this.syncBanner.set({ visible: true, done: false, label: 'Sincronizando carpetas locales y Google Drive...', percent: 35 });
    try {
      const items = await this.wails.scanLocalLibrary();
      this.library.set(items ?? []);
      const diff = (items?.length ?? 0) - before;
      this.syncBanner.set({
        visible: true,
        done: true,
        label: diff > 0 ? `✓ Sincronizado · +${diff} manga(s) nuevo(s)` : '✓ Sincronizado · Todo al día',
        percent: 100,
      });
      setTimeout(() => this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 }), 3200);
    } catch (e) {
      this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 });
      this.notify(String(e));
    }
  }

  isInLibrary(id: string): boolean {
    return this.library().some((i) => i.id === id);
  }

  async saveToLibrary(item: LibraryItem): Promise<void> {
    await this.wails.addToLibrary(item);
    this.library.set(await this.wails.getLibrary());
    this.notify('Guardado en biblioteca');
  }

  async deleteFromLibrary(id: string): Promise<void> {
    await this.wails.removeFromLibrary(id);
    this.library.set(await this.wails.getLibrary());
    this.selectedManga.set(null);
    this.notify('Eliminado de biblioteca');
  }

  // ---------- Detail & Reader ----------

  async openMangaDetail(item: LibraryItem): Promise<void> {
    this.selectedManga.set(item);
    this.chapters.set([]);
    this.loadingChapters.set(true);
    if (this.chapterUpdates()[item.id]) {
      void this.wails.markMangaSeen(item.id).then(async () => {
        this.chapterUpdates.set(await this.wails.getChapterUpdates().catch(() => ({})));
      });
    }
    try {
      const list = await this.wails.getChapters(item);
      this.chapters.set(list ?? []);
      void this.refreshChapterProgress(item.id, list ?? []);
    } catch (e) {
      this.notify('Error al cargar capítulos: ' + String(e));
    } finally {
      this.loadingChapters.set(false);
    }
  }

  closeDetail(): void {
    this.selectedManga.set(null);
  }

  @HostListener('window:keydown.escape')
  onEscapeKey(): void {
    if (!this.activeReader() && this.selectedManga()) {
      this.closeDetail();
    }
  }

  async navigateDriveBack(): Promise<void> {
    const bc = this.driveBreadcrumbs();
    if (bc.length <= 1) return;
    await this.navigateBreadcrumb(bc.length - 2);
  }

  startReading(manga: LibraryItem): void {
    const chs = this.chapters();
    if (chs.length === 0) return;
    const last = this.progressMap()[manga.id];
    const target = last ? chs.find((c) => c.id === last.chapterId) ?? chs[0] : chs[0];
    this.openChapter(manga, target);
  }

  openChapter(manga: LibraryItem, chapter: Chapter): void {
    this.activeReader.set({ manga, chapter });
  }

  async onReaderClosed(): Promise<void> {
    const curManga = this.selectedManga();
    this.activeReader.set(null);
    this.progressMap.set(await this.wails.getLatestProgressMap().catch(() => ({})));
    this.library.set(await this.wails.getLibrary().catch(() => this.library()));
    if (curManga && this.chapters().length > 0) {
      void this.refreshChapterProgress(curManga.id, this.chapters());
    }
    void this.syncCloudNow(true);
  }

  // ---------- Cloud Sync (Google Drive ink-sync.json + Cuenta Ink Supabase) ----------

  formatSyncTime(tsSec: number): string {
    if (!tsSec) return '';
    return new Date(tsSec * 1000).toLocaleString();
  }

  private async buildLocalSnapshot(): Promise<SyncSnapshot> {
    const s = this.settings();
    const lib = await this.wails.getLibrary().catch(() => this.library());
    const prog = await this.wails.getLatestProgressMap().catch(() => this.progressMap());
    return {
      version: 1,
      updatedAt: Math.floor(Date.now() / 1000),
      gdriveRootFolderId: s.gdriveRootFolderId || 'root',
      gdriveRootFolderName: s.gdriveRootFolderName || 'Mi Unidad',
      theme: s.theme,
      defaultReadingMode: s.defaultReadingMode,
      defaultZoomMode: s.defaultZoomMode,
      library: (lib ?? []).filter((i) => i.sourceType !== 'local'),
      progress: prog ?? {},
    };
  }

  private async applyMergedSnapshot(merged: SyncSnapshot): Promise<void> {
    const existingIds = new Set(this.library().map((i) => i.id));
    for (const item of merged.library ?? []) {
      if (item.sourceType === 'local') continue;
      if (!existingIds.has(item.id) || item.coverUrl) {
        await this.wails.addToLibrary(item).catch(() => {});
      }
    }
    const localProg = this.progressMap();
    for (const [mangaId, rp] of Object.entries(merged.progress ?? {})) {
      const lp = localProg[mangaId];
      if (!lp || (rp.updatedAt || 0) > (lp.updatedAt || 0)) {
        await this.wails.saveProgress(rp).catch(() => {});
      }
    }
    if (
      merged.gdriveRootFolderId &&
      merged.gdriveRootFolderId !== 'root' &&
      (!this.settingsForm.gdriveRootFolderId || this.settingsForm.gdriveRootFolderId === 'root')
    ) {
      this.settingsForm.gdriveRootFolderId = merged.gdriveRootFolderId;
      this.settingsForm.gdriveRootFolderName = merged.gdriveRootFolderName || 'Mangas';
      await this.persistSettings(false);
    }
    this.library.set(await this.wails.getLibrary().catch(() => this.library()));
    this.progressMap.set(await this.wails.getLatestProgressMap().catch(() => this.progressMap()));
  }

  async syncCloudNow(silent = false): Promise<void> {
    const hasDrive = this.settings().gdriveConnected;
    const hasAccount = !!this.cloudSync.session();
    if (!hasDrive && !hasAccount) {
      if (!silent) this.notify('Conecta Google Drive o inicia sesión en tu Cuenta Ink primero');
      return;
    }
    try {
      let snap = await this.buildLocalSnapshot();
      if (hasDrive) {
        snap = await this.cloudSync.syncWithGoogleDrive(
          snap,
          () => this.wails.readDriveSyncJSON(),
          (json) => this.wails.writeDriveSyncJSON(json),
        );
        await this.applyMergedSnapshot(snap);
      }
      if (hasAccount) {
        const merged = await this.cloudSync.syncWithSupabase(snap);
        if (merged) {
          await this.applyMergedSnapshot(merged);
        }
      }
      if (!silent) this.notify('✓ Biblioteca y progreso sincronizados en la nube');
    } catch (e) {
      if (!silent) this.notify('Sync: ' + String(e));
    }
  }

  async loginInkAccount(): Promise<void> {
    if (!this.accountEmail.trim() || this.accountPassword.length < 6) {
      this.notify('Ingresa correo y contraseña (mínimo 6 caracteres)');
      return;
    }
    this.accountBusy.set(true);
    try {
      await this.cloudSync.signIn(this.accountEmail, this.accountPassword);
      this.accountPassword = '';
      this.notify('Sesión iniciada — sincronizando...');
      await this.syncCloudNow(false);
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.accountBusy.set(false);
    }
  }

  async registerInkAccount(): Promise<void> {
    if (!this.accountEmail.trim() || this.accountPassword.length < 6) {
      this.notify('Ingresa correo y contraseña (mínimo 6 caracteres)');
      return;
    }
    this.accountBusy.set(true);
    try {
      const res = await this.cloudSync.signUp(this.accountEmail, this.accountPassword);
      this.accountPassword = '';
      if (res.needsConfirmation) {
        this.notify('Cuenta creada. Revisa tu correo para confirmar e iniciar sesión.');
      } else {
        this.notify('Cuenta Ink creada — sincronizando...');
        await this.syncCloudNow(false);
      }
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.accountBusy.set(false);
    }
  }

  logoutInkAccount(): void {
    this.cloudSync.signOut();
    this.notify('Sesión de Cuenta Ink cerrada');
  }

  async recoverInkPassword(): Promise<void> {
    if (!this.accountEmail.trim()) {
      this.notify('Escribe tu correo electrónico arriba primero');
      return;
    }
    this.accountBusy.set(true);
    try {
      await this.cloudSync.sendPasswordReset(this.accountEmail);
      this.notify('Te enviamos un correo para restablecer tu contraseña');
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.accountBusy.set(false);
    }
  }

  async submitNewPassword(): Promise<void> {
    if (this.newRecoveryPassword.length < 6) {
      this.notify('La contraseña debe tener al menos 6 caracteres');
      return;
    }
    if (this.newRecoveryPassword !== this.confirmRecoveryPassword) {
      this.notify('Las contraseñas no coinciden');
      return;
    }
    this.accountBusy.set(true);
    try {
      await this.cloudSync.completePasswordReset(this.newRecoveryPassword);
      this.newRecoveryPassword = '';
      this.confirmRecoveryPassword = '';
      this.notify('✓ Contraseña actualizada — ya puedes iniciar sesión');
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.accountBusy.set(false);
    }
  }

  // ---------- Sources ----------

  onSelectSource(id: string): void {
    this.selectedSourceId.set(id);
    this.searchResults.set([]);
    void this.runSearch();
  }

  async runSearch(): Promise<void> {
    if (!this.selectedSourceId()) return;
    this.searching.set(true);
    try {
      const res = await this.wails.searchSource(this.selectedSourceId(), this.searchQuery(), 1);
      this.searchResults.set(res ?? []);
    } catch (e) {
      this.notify('Error buscando: ' + String(e));
    } finally {
      this.searching.set(false);
    }
  }

  async openRemoteManga(res: MangaSearchResult): Promise<void> {
    const item: LibraryItem = {
      id: `${res.sourceId}_${res.id}`,
      title: res.title,
      sourceType: res.sourceType,
      sourceId: res.sourceId,
      pathOrId: res.id,
      format: 'remote',
      coverUrl: res.coverUrl,
      description: res.description,
      author: res.author,
      addedAt: Math.floor(Date.now() / 1000),
      lastReadAt: 0,
    };
    await this.openMangaDetail(item);
  }

  // ---------- Google Drive ----------

  currentDriveFolderId(): string {
    const bc = this.driveBreadcrumbs();
    return bc[bc.length - 1]?.id ?? 'root';
  }

  openGoogleCloudConsole(): void {
    void this.wails.openExternalURL('https://console.cloud.google.com/apis/credentials');
  }

  async importDriveJsonAndConnect(): Promise<void> {
    try {
      const updated = await this.wails.importDriveCredentialsJSON();
      if (!updated.gdriveClientId) return;
      this.settings.set(updated);
      this.settingsForm = structuredClone(updated);
      this.notify('Credenciales importadas. Abriendo Google...');
      await this.connectDrive();
    } catch (e) {
      this.notify(String(e));
    }
  }

  async splitDriveFolderIntoMangas(manga: LibraryItem): Promise<void> {
    this.importingDrive.set(true);
    try {
      this.settingsForm.gdriveRootFolderId = manga.pathOrId;
      this.settingsForm.gdriveRootFolderName = manga.title;
      await this.persistSettings(false);
      await this.wails.removeFromLibrary(manga.id);
      const items = await this.wails.importDriveFolderToLibrary(manga.pathOrId);
      this.library.set(items ?? []);
      this.selectedManga.set(null);
      this.notify(`"${manga.title}" separado en mangas individuales`);
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.importingDrive.set(false);
    }
  }

  async useCurrentDriveFolderAsLibrary(): Promise<void> {
    const bc = this.driveBreadcrumbs();
    const curr = bc[bc.length - 1];
    if (!curr) return;
    this.importingDrive.set(true);
    this.syncBanner.set({ visible: true, done: false, label: `Importando "${curr.name}"...`, percent: 12 });
    try {
      this.settingsForm.gdriveRootFolderId = curr.id;
      this.settingsForm.gdriveRootFolderName = curr.name;
      await this.persistSettings(false);
      const items = await this.wails.importDriveFolderToLibrary(curr.id);
      this.library.set(items ?? []);
      this.tab.set('library');
      if (this.wails.isDesktop) {
        this.syncBanner.set({ visible: true, done: true, label: `✓ Carpeta "${curr.name}" importada`, percent: 100 });
        setTimeout(() => this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 }), 3200);
      }
      this.notify(`Carpeta "${curr.name}" vinculada — todos tus mangas están en Biblioteca`);
    } catch (e) {
      this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 });
      this.notify(String(e));
    } finally {
      this.importingDrive.set(false);
    }
  }

  async pinCurrentDriveFolderAsHome(): Promise<void> {
    const bc = this.driveBreadcrumbs();
    const curr = bc[bc.length - 1];
    if (!curr) return;
    this.settingsForm.gdriveRootFolderId = curr.id;
    this.settingsForm.gdriveRootFolderName = curr.name;
    await this.persistSettings(false);
    this.notify(`Carpeta "${curr.name}" fijada como inicio de Drive`);
  }

  async pickFromGoogleDrive(): Promise<void> {
    this.importingDrive.set(true);
    try {
      const picked = await this.wails.openGoogleDrivePicker();
      if (!picked.length) return;
      let latest = this.library();
      let expandedFolder = false;
      for (const entry of picked) {
        if (entry.isFolder) {
          const children = await this.wails.listDriveFolder(entry.id).catch(() => []);
          const hasMangaChildren = children.some(
            (c) => c.isFolder || c.format === 'cbz' || c.format === 'zip' || c.format === 'pdf',
          );
          if (hasMangaChildren) {
            this.settingsForm.gdriveRootFolderId = entry.id;
            this.settingsForm.gdriveRootFolderName = entry.name;
            await this.persistSettings(false);
            latest = (await this.wails.importDriveFolderToLibrary(entry.id)) ?? latest;
            expandedFolder = true;
            continue;
          }
        }
        latest = (await this.wails.addDriveItemToLibrary(entry)) ?? latest;
      }
      this.library.set(latest);
      if (expandedFolder) {
        this.tab.set('library');
        this.notify('Carpeta vinculada — todos tus mangas están en Biblioteca');
      } else {
        this.notify(`${picked.length} manga(s) añadidos desde Google Drive`);
      }
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.importingDrive.set(false);
    }
  }

  async connectDrive(): Promise<void> {
    this.connectingDrive.set(true);
    try {
      await this.persistSettings(false);
      await this.wails.connectGoogleDrive();
      const s = await this.wails.getSettings();
      this.settings.set(s);
      this.settingsForm = structuredClone(s);
      this.notify('Google Drive conectado');
      const rootId = s.gdriveRootFolderId || 'root';
      const rootName = s.gdriveRootFolderName || 'Mi Unidad';
      this.driveBreadcrumbs.set(
        rootId === 'root'
          ? [{ id: 'root', name: 'Mi Unidad' }]
          : [{ id: 'root', name: 'Mi Unidad' }, { id: rootId, name: rootName }],
      );
      await this.loadDriveFolder(rootId);
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.connectingDrive.set(false);
    }
  }

  async disconnectDrive(): Promise<void> {
    await this.wails.disconnectGoogleDrive();
    const s = await this.wails.getSettings();
    this.settings.set(s);
    this.settingsForm = structuredClone(s);
    this.driveEntries.set([]);
    this.notify('Google Drive desconectado');
  }

  async loadDriveFolder(folderId: string): Promise<void> {
    this.loadingDrive.set(true);
    this.driveEntries.set([]);
    try {
      const entries = await this.wails.listDriveFolder(folderId);
      this.driveEntries.set(entries ?? []);
    } catch (e) {
      this.notify('Drive: ' + String(e));
    } finally {
      this.loadingDrive.set(false);
    }
  }

  async navigateBreadcrumb(index: number): Promise<void> {
    const next = this.driveBreadcrumbs().slice(0, index + 1);
    this.driveBreadcrumbs.set(next);
    await this.loadDriveFolder(next[next.length - 1].id);
  }

  async readCurrentDriveFolder(): Promise<void> {
    const bc = this.driveBreadcrumbs();
    const curr = bc[bc.length - 1];
    if (!curr) return;
    const item: LibraryItem = {
      id: `gdrive_${curr.id}`,
      title: curr.name,
      sourceType: 'gdrive',
      sourceId: 'gdrive',
      pathOrId: curr.id,
      format: 'folder',
      coverUrl: '',
      description: '',
      author: '',
      addedAt: Math.floor(Date.now() / 1000),
      lastReadAt: 0,
    };
    const ch: Chapter = {
      id: curr.id,
      mangaId: item.id,
      title: curr.name,
      number: 1,
      volume: '',
      language: '',
      sourceType: 'gdrive',
      sourceId: 'gdrive',
      pathOrId: curr.id,
      format: 'folder',
      pageCount: this.driveImageCount(),
      isOffline: false,
    };
    this.chapters.set([ch]);
    this.openChapter(item, ch);
  }

  async openDriveEntry(entry: DriveEntry): Promise<void> {
    if (entry.isFolder) {
      this.driveBreadcrumbs.update((b) => [...b, { id: entry.id, name: entry.name }]);
      await this.loadDriveFolder(entry.id);
      return;
    }
    if (entry.format === 'image') {
      await this.readCurrentDriveFolder();
      return;
    }
    const item: LibraryItem = {
      id: `gdrive_${entry.id}`,
      title: entry.name.replace(/\.(cbz|zip|pdf)$/i, ''),
      sourceType: 'gdrive',
      sourceId: 'gdrive',
      pathOrId: entry.id,
      format: entry.format,
      coverUrl: '',
      description: '',
      author: '',
      addedAt: Math.floor(Date.now() / 1000),
      lastReadAt: 0,
    };
    await this.openMangaDetail(item);
  }

  async pinDriveOffline(entry: DriveEntry): Promise<void> {
    try {
      this.notify('Descargando a caché offline...');
      await this.wails.cacheDriveFile(entry.id, entry.format);
      this.notify('Disponible offline');
      await this.loadDriveFolder(this.currentDriveFolderId());
    } catch (e) {
      this.notify(String(e));
    }
  }

  driveEntryPreview(entry: DriveEntry): string {
    if (!this.wails.isDesktop) {
      return entry.thumbnailUrl || '';
    }
    if (entry.format === 'image') {
      return `/media/gdrive?fileId=${encodeURIComponent(entry.id)}&format=image`;
    }
    if (entry.thumbnailUrl) {
      return `/media/proxy?url=${encodeURIComponent(entry.thumbnailUrl)}`;
    }
    return '';
  }

  toggleDriveSelectMode(): void {
    const next = !this.driveSelectMode();
    this.driveSelectMode.set(next);
    this.selectedDriveIds.set(new Set());
  }

  toggleSelectDriveEntry(id: string): void {
    const next = new Set(this.selectedDriveIds());
    if (next.has(id)) next.delete(id);
    else next.add(id);
    this.selectedDriveIds.set(next);
  }

  toggleSelectAllDrive(): void {
    if (this.allDriveSelected()) {
      this.selectedDriveIds.set(new Set());
    } else {
      this.selectedDriveIds.set(new Set(this.driveEntries().map((e) => e.id)));
    }
  }

  async importSelectedDriveEntries(): Promise<void> {
    const ids = this.selectedDriveIds();
    const chosen = this.driveEntries().filter((e) => ids.has(e.id));
    if (chosen.length === 0) return;
    this.importingDrive.set(true);
    this.syncBanner.set({ visible: true, done: false, label: `Importando (0/${chosen.length})...`, percent: 5 });
    try {
      let latest = this.library();
      for (let i = 0; i < chosen.length; i++) {
        const entry = chosen[i];
        this.syncBanner.set({
          visible: true,
          done: false,
          label: `Importando (${i + 1}/${chosen.length}): ${entry.name}`,
          percent: Math.round(((i + 1) / chosen.length) * 100),
        });
        latest = (await this.wails.addDriveItemToLibrary(entry)) ?? latest;
      }
      this.library.set(latest);
      this.driveSelectMode.set(false);
      this.selectedDriveIds.set(new Set());
      this.syncBanner.set({
        visible: true,
        done: true,
        label: `✓ ${chosen.length} elemento(s) importados`,
        percent: 100,
      });
      setTimeout(() => this.syncBanner.set({ visible: false, done: false, label: '', percent: 0 }), 3200);
      this.notify(`${chosen.length} elemento(s) agregados — cargando portadas HD`);
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.importingDrive.set(false);
    }
  }

  async importCurrentDriveFolder(): Promise<void> {
    this.importingDrive.set(true);
    try {
      const items = await this.wails.importDriveFolderToLibrary(this.currentDriveFolderId());
      this.library.set(items ?? []);
      this.notify('Mangas agregados — cargando portadas en segundo plano');
    } catch (e) {
      this.notify(String(e));
    } finally {
      this.importingDrive.set(false);
    }
  }

  async saveDriveToLibrary(entry: DriveEntry): Promise<void> {
    try {
      const items = await this.wails.addDriveItemToLibrary(entry);
      this.library.set(items ?? []);
      this.notify(`"${entry.name}" agregado a Biblioteca`);
    } catch (e) {
      this.notify(String(e));
    }
  }

  // ---------- Settings ----------

  async persistSettings(showToast = true): Promise<void> {
    this.settingsForm.mangadexLanguages = this.mangadexLangInput
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean);
    const saved = await this.wails.saveSettings(this.settingsForm);
    this.settings.set(saved);
    this.settingsForm = structuredClone(saved);
    this.sources.set(await this.wails.listSources());
    if (showToast) this.notify('Ajustes guardados');
  }

  editCustomSource(cs: { id: string; name: string; baseUrl: string }): void {
    this.editingCustomSourceId = cs.id;
    this.newCustomSourceName = cs.name;
    this.newCustomSourceUrl = cs.baseUrl;
  }

  cancelEditCustomSource(): void {
    this.editingCustomSourceId = '';
    this.newCustomSourceName = '';
    this.newCustomSourceUrl = '';
  }

  async addCustomSource(): Promise<void> {
    if (!this.newCustomSourceName.trim() || !this.newCustomSourceUrl.trim()) return;
    const wasEditing = this.editingCustomSourceId;
    if (wasEditing) {
      await this.wails.removeCustomSource(wasEditing);
    }
    const srcs = await this.wails.addCustomSource(this.newCustomSourceName, this.newCustomSourceUrl);
    this.sources.set(srcs);
    const s = await this.wails.getSettings();
    this.settings.set(s);
    this.settingsForm = structuredClone(s);
    this.cancelEditCustomSource();
    this.notify(wasEditing ? 'Fuente web actualizada' : 'Fuente web añadida');
  }

  async removeCustomSource(id: string): Promise<void> {
    if (this.editingCustomSourceId === id) this.cancelEditCustomSource();
    const srcs = await this.wails.removeCustomSource(id);
    this.sources.set(srcs);
    const s = await this.wails.getSettings();
    this.settings.set(s);
    this.settingsForm = structuredClone(s);
    this.notify('Fuente web eliminada');
  }

  editOpds(feed: { id: string; name: string; url: string; username: string; password: string }): void {
    this.editingOpdsId = feed.id;
    this.newOpdsName = feed.name;
    this.newOpdsUrl = feed.url;
    this.newOpdsUser = feed.username || '';
    this.newOpdsPass = feed.password || '';
  }

  cancelEditOpds(): void {
    this.editingOpdsId = '';
    this.newOpdsName = '';
    this.newOpdsUrl = '';
    this.newOpdsUser = '';
    this.newOpdsPass = '';
  }

  async addOpds(): Promise<void> {
    if (!this.newOpdsName.trim() || !this.newOpdsUrl.trim()) return;
    const wasEditing = this.editingOpdsId;
    if (wasEditing) {
      await this.wails.removeOPDSFeed(wasEditing);
    }
    const srcs = await this.wails.addOPDSFeed(
      this.newOpdsName,
      this.newOpdsUrl,
      this.newOpdsUser,
      this.newOpdsPass,
    );
    this.sources.set(srcs);
    const s = await this.wails.getSettings();
    this.settings.set(s);
    this.settingsForm = structuredClone(s);
    this.cancelEditOpds();
    this.notify(wasEditing ? 'Servidor OPDS actualizado' : 'Servidor OPDS añadido');
  }

  async removeOpds(id: string): Promise<void> {
    if (this.editingOpdsId === id) this.cancelEditOpds();
    const srcs = await this.wails.removeOPDSFeed(id);
    this.sources.set(srcs);
    const s = await this.wails.getSettings();
    this.settings.set(s);
    this.settingsForm = structuredClone(s);
    this.notify('Servidor OPDS eliminado');
  }

  async removeLocalFolder(folder: string): Promise<void> {
    this.settingsForm.localFolders = this.settingsForm.localFolders.filter((f) => f !== folder);
    await this.persistSettings();
  }

  async clearCache(): Promise<void> {
    await this.wails.clearCache();
    this.cacheStats.set(await this.wails.getCacheStats());
    this.notify('Caché offline limpiado');
  }

  formatBytes(bytes: number): string {
    if (bytes < 1024) return `${bytes} B`;
    if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
    return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  }
}
