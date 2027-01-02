import {
  Component,
  ElementRef,
  EventEmitter,
  HostListener,
  Input,
  OnChanges,
  OnDestroy,
  Output,
  SimpleChanges,
  ViewChild,
  signal,
} from '@angular/core';
import { CommonModule } from '@angular/common';
import * as pdfjsLib from 'pdfjs-dist';
import {
  Chapter,
  LibraryItem,
  Page,
  ReadingMode,
  ZoomMode,
} from '../../models/ink.models';
import { WailsService } from '../../services/wails.service';

pdfjsLib.GlobalWorkerOptions.workerSrc = 'assets/pdf.worker.min.mjs';

@Component({
  selector: 'ink-reader',
  standalone: true,
  imports: [CommonModule],
  template: `
    <div class="reader-shell" (wheel)="onWheel($event)">
      <!-- Top HUD -->
      <header class="hud hud-top" [class.hidden]="!hudVisible()">
        <div class="hud-left">
          <button class="btn btn-ghost back-btn" (click)="closeReader()" title="Volver (Esc)">
            <span class="back-arrow">←</span>
            <span class="desktop-only">Volver</span>
          </button>
          <div class="titles">
            <div class="manga-title">{{ manga.title }}</div>
            <div class="chapter-title">{{ chapter.title }}</div>
          </div>
        </div>

        <button
          class="btn mobile-settings-btn"
          [class.btn-primary]="settingsOpen()"
          (click)="settingsOpen.set(!settingsOpen())"
          title="Ajustes de lectura">
          ⚙ Vista
        </button>

        <div class="hud-controls" [class.mobile-open]="settingsOpen()">
          <div class="control-row">
            <span class="control-label mobile-only">Lectura</span>
            <div class="segmented">
              <button
                [class.active]="readingMode() === 'webtoon'"
                (click)="setReadingMode('webtoon')"
                title="Modo Cascada (Webtoon)">
                Cascada
              </button>
              <button
                [class.active]="readingMode() === 'rtl'"
                (click)="setReadingMode('rtl')"
                title="Página a página (Japonés RTL)">
                RTL
              </button>
              <button
                [class.active]="readingMode() === 'ltr'"
                (click)="setReadingMode('ltr')"
                title="Página a página (Occidental LTR)">
                LTR
              </button>
            </div>
          </div>

          <div class="control-row">
            <span class="control-label mobile-only">Ajuste</span>
            <div class="segmented">
              <button
                [class.active]="zoomMode() === 'fit-width'"
                (click)="setZoomMode('fit-width')">
                Ancho
              </button>
              <button
                [class.active]="zoomMode() === 'fit-height'"
                (click)="setZoomMode('fit-height')">
                Alto
              </button>
              <button
                [class.active]="zoomMode() === 'original'"
                (click)="setZoomMode('original')">
                1:1
              </button>
            </div>
          </div>

          <div class="control-row">
            <span class="control-label mobile-only">Zoom</span>
            <div class="zoom-box">
              <button class="btn btn-ghost icon-btn" (click)="adjustZoom(-0.15)" title="Alejar (-)">−</button>
              <span class="zoom-label" (click)="resetZoom()" title="Restablecer zoom (0)">
                {{ Math.round(zoomScale() * 100) }}%
              </span>
              <button class="btn btn-ghost icon-btn" (click)="adjustZoom(0.15)" title="Acercar (+)">+</button>
            </div>
          </div>

          <div class="control-row">
            <span class="control-label mobile-only">Brillo</span>
            <div class="zoom-box dimmer-box" title="Brillo nocturno">
              <span class="dimmer-icon">☀</span>
              <input
                type="range"
                min="30"
                max="100"
                [value]="brightness()"
                (input)="onBrightness($event)"
                class="dimmer-slider" />
            </div>
          </div>
        </div>
      </header>

      @if (brightness() < 100) {
        <div class="night-dimmer" [style.opacity]="(100 - brightness()) / 100"></div>
      }

      <!-- Main Viewport -->
      <main
        #viewport
        class="viewport"
        [class.webtoon]="readingMode() === 'webtoon'"
        [class.paged]="readingMode() !== 'webtoon'"
        (scroll)="onViewportScroll()"
        (click)="onViewportClick($event)">

        @if (loading()) {
          <div class="center-state">
            <div class="spinner"></div>
            <p class="loading-title">{{ loadingMessage() }}</p>
            <div class="loading-bar-wrap">
              <div class="loading-bar-track">
                <div class="loading-bar-fill" [style.width.%]="loadingPercent()"></div>
              </div>
              @if (loadingPercent() > 0) {
                <span class="loading-pct">{{ loadingPercent() }}%</span>
              }
            </div>
          </div>
        } @else if (error()) {
          <div class="center-state">
            <p class="error-text">{{ error() }}</p>
            <button class="btn" (click)="loadChapter()">Reintentar</button>
          </div>
        } @else if (pages().length === 0) {
          <div class="center-state">
            <p>No se encontraron páginas en este capítulo.</p>
          </div>
        } @else if (readingMode() === 'webtoon') {
          <div class="webtoon-stack" [style.width.%]="zoomMode() === 'fit-width' ? Math.min(100, 100 * zoomScale()) : null">
            @for (p of pages(); track p.index) {
              <img
                [src]="p.url"
                [alt]="'Página ' + (p.index + 1)"
                class="page-img webtoon-img"
                [class.fit-width]="zoomMode() === 'fit-width'"
                [class.fit-height]="zoomMode() === 'fit-height'"
                [class.original]="zoomMode() === 'original'"
                [style.transform]="zoomMode() !== 'fit-width' && zoomScale() !== 1 ? 'scale(' + zoomScale() + ')' : null"
                loading="lazy"
                decoding="async"
                [attr.data-page-index]="p.index" />
            }
            <div class="chapter-end-card" (click)="$event.stopPropagation()">
              <p class="chapter-end-sub">✓ Fin de {{ chapter.title }}</p>
              @if (hasNextChapter()) {
                <button class="btn btn-primary chapter-end-btn" (click)="goAdjacentChapter(1)">
                  Siguiente: {{ nextChapterTitle() }} →
                </button>
              } @else {
                <p class="chapter-end-done">¡Has finalizado {{ manga.title }}!</p>
                <button class="btn btn-primary chapter-end-btn" (click)="closeReader()">
                  ← Volver a la biblioteca
                </button>
              }
            </div>
          </div>
        } @else {
          <div class="paged-stage">
            @if (currentPage(); as p) {
              <img
                [src]="p.url"
                [alt]="'Página ' + (p.index + 1)"
                class="page-img paged-img"
                [class.fit-width]="zoomMode() === 'fit-width'"
                [class.fit-height]="zoomMode() === 'fit-height'"
                [class.original]="zoomMode() === 'original'"
                [style.transform]="zoomScale() !== 1 ? 'scale(' + zoomScale() + ')' : null"
                decoding="async" />
            }
            @if (pages().length > 0 && currentPageIndex() >= pages().length - 1) {
              <div class="paged-next-bar" (click)="$event.stopPropagation()">
                @if (hasNextChapter()) {
                  <button class="btn btn-primary" (click)="goAdjacentChapter(1)">
                    Siguiente: {{ nextChapterTitle() }} →
                  </button>
                } @else {
                  <button class="btn btn-primary" (click)="closeReader()">
                    ✓ Finalizado · Volver
                  </button>
                }
              </div>
            }
          </div>
        }
      </main>

      <!-- Bottom HUD -->
      <footer class="hud hud-bottom" [class.hidden]="!hudVisible()">
        <button
          class="btn nav-ch-btn"
          [disabled]="!hasPrevChapter()"
          (click)="goAdjacentChapter(-1)"
          title="Capítulo anterior">
          ← <span class="desktop-only">Cap. anterior</span>
        </button>

        <div class="scrubber">
          <span class="page-counter">
            {{ pages().length ? currentPageIndex() + 1 : 0 }} / {{ pages().length }}
          </span>
          <input
            type="range"
            [min]="0"
            [max]="Math.max(0, pages().length - 1)"
            [value]="currentPageIndex()"
            [dir]="readingMode() === 'rtl' ? 'rtl' : 'ltr'"
            (input)="onScrub($event)" />
          <span class="saved-indicator desktop-only">{{ savedLabel() }}</span>
        </div>

        <button
          class="btn nav-ch-btn"
          [disabled]="!hasNextChapter()"
          (click)="goAdjacentChapter(1)"
          title="Capítulo siguiente">
          <span class="desktop-only">Cap. siguiente</span> →
        </button>
      </footer>
    </div>
  `,
  styles: [`
    .reader-shell {
      position: fixed;
      inset: 0;
      z-index: 50;
      background: var(--bg);
      display: flex;
      flex-direction: column;
    }

    .hud {
      position: fixed;
      left: 0;
      right: 0;
      z-index: 60;
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
      padding: 12px 20px;
      background: var(--overlay);
      backdrop-filter: blur(14px);
      border-color: var(--border);
      transition: transform 0.2s ease, opacity 0.2s ease;
    }

    .hud-top {
      top: 0;
      padding-top: calc(10px + env(safe-area-inset-top));
      border-bottom: 1px solid var(--border);
    }

    .hud-top.hidden {
      transform: translateY(-100%);
      opacity: 0;
      pointer-events: none;
    }

    .hud-bottom {
      bottom: 0;
      padding-bottom: calc(10px + env(safe-area-inset-bottom));
      border-top: 1px solid var(--border);
    }

    .hud-bottom.hidden {
      transform: translateY(100%);
      opacity: 0;
      pointer-events: none;
    }

    .hud-left {
      display: flex;
      align-items: center;
      gap: 12px;
      min-width: 0;
    }

    .titles {
      min-width: 0;
    }

    .manga-title {
      font-size: 13px;
      font-weight: 600;
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
      max-width: 280px;
    }

    .chapter-title {
      font-size: 12px;
      color: var(--text-muted);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
      max-width: 280px;
    }

    .hud-controls {
      display: flex;
      align-items: center;
      gap: 10px;
      flex-wrap: wrap;
    }

    .control-row {
      display: flex;
      align-items: center;
      gap: 8px;
    }

    .mobile-settings-btn,
    .mobile-only {
      display: none;
    }

    .back-btn {
      padding: 6px 10px;
    }

    .back-arrow {
      font-size: 16px;
      line-height: 1;
    }

    @media (max-width: 768px) {
      .desktop-only {
        display: none;
      }

      .mobile-only {
        display: inline-block;
      }

      .mobile-settings-btn {
        display: inline-flex;
        padding: 7px 12px;
        font-size: 12px;
        border-radius: 999px;
      }

      .hud {
        gap: 10px;
        padding: 10px 14px;
      }

      .hud-top {
        padding-top: calc(10px + env(safe-area-inset-top));
      }

      .hud-bottom {
        padding-bottom: calc(12px + env(safe-area-inset-bottom));
      }

      .hud-left {
        flex: 1;
        min-width: 0;
        gap: 8px;
      }

      .manga-title,
      .chapter-title {
        max-width: 100%;
      }

      .hud-controls {
        display: none;
      }

      .hud-controls.mobile-open {
        position: fixed;
        top: calc(58px + env(safe-area-inset-top));
        left: 14px;
        right: 14px;
        display: flex;
        flex-direction: column;
        align-items: stretch;
        gap: 12px;
        padding: 14px 16px;
        border-radius: 16px;
        background: rgba(18, 18, 18, 0.96);
        backdrop-filter: blur(20px);
        border: 1px solid var(--border);
        box-shadow: 0 18px 40px rgba(0, 0, 0, 0.55);
        z-index: 65;
      }

      .control-row {
        justify-content: space-between;
      }

      .control-label {
        font-size: 12px;
        font-weight: 500;
        color: var(--text-muted);
      }

      .nav-ch-btn {
        padding: 8px 12px;
        border-radius: 999px;
      }

      .page-counter {
        min-width: 52px;
        font-size: 12px;
      }
    }

    .segmented {
      display: inline-flex;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 2px;
    }

    .segmented button {
      border: none;
      background: transparent;
      color: var(--text-muted);
      padding: 5px 10px;
      border-radius: 8px;
      font-size: 12px;
      font-weight: 500;
      cursor: pointer;
    }

    .segmented button.active {
      background: var(--accent);
      color: var(--accent-text);
    }

    .zoom-box {
      display: inline-flex;
      align-items: center;
      gap: 4px;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 2px 6px;
    }

    .icon-btn {
      padding: 4px 8px;
    }

    .zoom-label {
      font-size: 12px;
      font-variant-numeric: tabular-nums;
      min-width: 42px;
      text-align: center;
      cursor: pointer;
    }

    .dimmer-box {
      padding: 4px 10px;
      gap: 6px;
    }

    .dimmer-icon {
      font-size: 12px;
      color: var(--text-muted);
    }

    .dimmer-slider {
      width: 68px;
      accent-color: var(--accent);
      cursor: pointer;
    }

    .night-dimmer {
      position: fixed;
      inset: 0;
      z-index: 58;
      background: #000000;
      pointer-events: none;
    }

    .viewport {
      flex: 1;
      overflow: auto;
      position: relative;
      display: flex;
      flex-direction: column;
      align-items: center;
    }

    .viewport.paged {
      justify-content: center;
    }

    .webtoon-stack {
      display: flex;
      flex-direction: column;
      align-items: center;
      width: 100%;
      max-width: 980px;
      margin: 0 auto;
      padding: 0;
    }

    .paged-stage {
      min-height: 100%;
      width: 100%;
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      padding: 16px;
      gap: 14px;
    }

    .chapter-end-card {
      width: 100%;
      max-width: 440px;
      margin: 28px auto calc(96px + env(safe-area-inset-bottom));
      padding: 24px 20px;
      border-radius: 16px;
      background: var(--surface);
      border: 1px solid var(--border);
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 12px;
      text-align: center;
    }

    .chapter-end-sub {
      font-size: 13px;
      color: var(--success);
      font-weight: 600;
    }

    .chapter-end-done {
      font-size: 15px;
      font-weight: 600;
      color: var(--text);
    }

    .chapter-end-btn {
      width: 100%;
      padding: 12px 16px;
      font-size: 14px;
      font-weight: 600;
      overflow: hidden;
      text-overflow: ellipsis;
    }

    .paged-next-bar {
      position: fixed;
      bottom: calc(74px + env(safe-area-inset-bottom));
      left: 50%;
      transform: translateX(-50%);
      z-index: 55;
      max-width: calc(100vw - 32px);
    }

    .page-img {
      display: block;
      transform-origin: center top;
      transition: transform 0.1s ease;
    }

    .webtoon-img.fit-width {
      width: 100%;
      height: auto;
    }

    .webtoon-img.fit-height {
      height: 100vh;
      width: auto;
      max-width: 100%;
    }

    .webtoon-img.original {
      width: auto;
      height: auto;
      max-width: none;
    }

    .paged-img.fit-width {
      width: min(960px, 94vw);
      height: auto;
    }

    .paged-img.fit-height {
      max-height: calc(100vh - 24px);
      width: auto;
      max-width: 96vw;
    }

    .paged-img.original {
      width: auto;
      height: auto;
      max-width: none;
    }

    .scrubber {
      flex: 1;
      max-width: 560px;
      display: flex;
      align-items: center;
      gap: 12px;
    }

    .scrubber input[type='range'] {
      flex: 1;
      accent-color: var(--accent);
      cursor: pointer;
    }

    .page-counter {
      font-size: 12px;
      font-variant-numeric: tabular-nums;
      min-width: 58px;
    }

    .saved-indicator {
      font-size: 11px;
      color: var(--text-muted);
      min-width: 64px;
      text-align: right;
    }

    .center-state {
      margin: auto;
      text-align: center;
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 12px;
      color: var(--text-muted);
    }

    .error-text {
      color: var(--danger);
    }

    .spinner {
      width: 30px;
      height: 30px;
      border-radius: 50%;
      border: 2.5px solid var(--border);
      border-top-color: var(--accent);
      animation: spin 0.7s linear infinite;
    }

    .loading-title {
      font-size: 13px;
      color: var(--text);
      font-weight: 500;
      text-align: center;
      max-width: 280px;
    }

    .loading-bar-wrap {
      width: min(260px, 76vw);
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 6px;
    }

    .loading-bar-track {
      width: 100%;
      height: 5px;
      border-radius: 999px;
      background: var(--border);
      overflow: hidden;
    }

    .loading-bar-fill {
      height: 100%;
      background: var(--accent);
      border-radius: 999px;
      transition: width 0.18s ease;
    }

    .loading-pct {
      font-size: 11px;
      color: var(--text-muted);
      font-variant-numeric: tabular-nums;
    }

    @keyframes spin {
      to { transform: rotate(360deg); }
    }
  `],
})
export class ReaderComponent implements OnChanges, OnDestroy {
  @Input({ required: true }) manga!: LibraryItem;
  @Input({ required: true }) chapter!: Chapter;
  @Input() chapters: Chapter[] = [];
  @Input() defaultReadingMode: ReadingMode = 'webtoon';
  @Input() defaultZoomMode: ZoomMode = 'fit-width';

  @Output() closed = new EventEmitter<void>();
  @Output() chapterSelected = new EventEmitter<Chapter>();

  @ViewChild('viewport') viewportRef?: ElementRef<HTMLElement>;

  readonly Math = Math;
  readonly pages = signal<Page[]>([]);
  readonly loading = signal(true);
  readonly loadingMessage = signal('Cargando páginas...');
  readonly loadingPercent = signal(5);
  readonly error = signal('');
  readonly hudVisible = signal(true);
  readonly settingsOpen = signal(false);
  readonly readingMode = signal<ReadingMode>('webtoon');
  readonly zoomMode = signal<ZoomMode>('fit-width');
  readonly zoomScale = signal(1);
  readonly brightness = signal(100);
  readonly currentPageIndex = signal(0);
  readonly savedLabel = signal('');

  private wakeLock: { release?: () => Promise<void> } | null = null;
  private saveTimer: ReturnType<typeof setTimeout> | null = null;
  private pdfObjectUrls: string[] = [];
  private readonly onReaderProgress = (ev: Event): void => {
    const detail = (ev as CustomEvent<{ label: string; percent: number }>).detail;
    if (!detail) return;
    this.loadingMessage.set(detail.label);
    this.loadingPercent.set(detail.percent);
  };

  constructor(private wails: WailsService) {
    window.addEventListener('ink:reader-progress', this.onReaderProgress);
    void this.requestWakeLock();
  }

  private async requestWakeLock(): Promise<void> {
    try {
      const nav = navigator as unknown as { wakeLock?: { request: (t: string) => Promise<{ release?: () => Promise<void> }> } };
      if (nav.wakeLock) {
        this.wakeLock = await nav.wakeLock.request('screen');
      }
    } catch {
      // ignore if unsupported or not visible
    }
  }

  onBrightness(e: Event): void {
    const val = Number((e.target as HTMLInputElement).value);
    this.brightness.set(Math.min(100, Math.max(30, val)));
  }

  ngOnChanges(changes: SimpleChanges): void {
    if (changes['chapter']) {
      this.readingMode.set(this.defaultReadingMode);
      this.zoomMode.set(this.defaultZoomMode);
      this.zoomScale.set(1);
      this.loadingPercent.set(5);
      void this.loadChapter();
    }
  }

  ngOnDestroy(): void {
    window.removeEventListener('ink:reader-progress', this.onReaderProgress);
    void this.wakeLock?.release?.().catch(() => {});
    this.flushSaveProgress();
    this.revokePdfUrls();
  }

  currentPage(): Page | undefined {
    return this.pages()[this.currentPageIndex()];
  }

  private revokePdfUrls(): void {
    for (const u of this.pdfObjectUrls) {
      URL.revokeObjectURL(u);
    }
    this.pdfObjectUrls = [];
  }

  async loadChapter(): Promise<void> {
    this.loading.set(true);
    this.loadingMessage.set('Cargando páginas...');
    this.error.set('');
    this.revokePdfUrls();

    try {
      const [rawPages, saved] = await Promise.all([
        this.wails.getPages(this.chapter),
        this.wails.getChapterProgress(this.manga.id, this.chapter.id).catch(() => null),
      ]);

      let finalPages = rawPages;
      if (rawPages.length === 1 && rawPages[0].format === 'pdf') {
        this.loadingMessage.set('Renderizando PDF...');
        finalPages = await this.renderPdfPages(rawPages[0].url);
      }

      this.pages.set(finalPages);

      if (saved) {
        if (saved.readingMode) this.readingMode.set(saved.readingMode);
        if (saved.zoomMode) this.zoomMode.set(saved.zoomMode);
        const clamped = Math.min(Math.max(0, saved.pageIndex), Math.max(0, finalPages.length - 1));
        this.currentPageIndex.set(clamped);

        if (this.readingMode() === 'webtoon') {
          setTimeout(() => {
            const el = this.viewportRef?.nativeElement;
            if (el && saved.scrollPercent > 0) {
              el.scrollTop = saved.scrollPercent * (el.scrollHeight - el.clientHeight);
            }
          }, 120);
        }
      } else {
        this.currentPageIndex.set(0);
      }
    } catch (err: unknown) {
      this.error.set(err instanceof Error ? err.message : String(err));
    } finally {
      this.loading.set(false);
    }
  }

  private async renderPdfPages(pdfUrl: string): Promise<Page[]> {
    const task = pdfjsLib.getDocument(pdfUrl);
    const pdf = await task.promise;
    const out: Page[] = [];

    for (let i = 1; i <= pdf.numPages; i++) {
      this.loadingMessage.set(`Renderizando PDF (${i}/${pdf.numPages})...`);
      const page = await pdf.getPage(i);
      const viewport = page.getViewport({ scale: 1.75 });
      const canvas = document.createElement('canvas');
      canvas.width = viewport.width;
      canvas.height = viewport.height;
      const ctx = canvas.getContext('2d');
      if (!ctx) continue;

      await page.render({ canvasContext: ctx, viewport }).promise;
      const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/webp', 0.92));
      if (blob) {
        const objUrl = URL.createObjectURL(blob);
        this.pdfObjectUrls.push(objUrl);
        out.push({
          index: i - 1,
          url: objUrl,
          format: 'image',
          name: `Página ${i}`,
        });
      }
    }
    return out;
  }

  setReadingMode(mode: ReadingMode): void {
    this.readingMode.set(mode);
    this.scheduleSaveProgress();
  }

  setZoomMode(mode: ZoomMode): void {
    this.zoomMode.set(mode);
    this.zoomScale.set(1);
    this.scheduleSaveProgress();
  }

  adjustZoom(delta: number): void {
    const next = Math.min(2.5, Math.max(0.5, Number((this.zoomScale() + delta).toFixed(2))));
    this.zoomScale.set(next);
  }

  resetZoom(): void {
    this.zoomScale.set(1);
  }

  onWheel(e: WheelEvent): void {
    if (e.ctrlKey) {
      e.preventDefault();
      this.adjustZoom(e.deltaY < 0 ? 0.1 : -0.1);
    }
  }

  onViewportClick(e: MouseEvent): void {
    if (this.loading() || this.pages().length === 0) return;
    const width = window.innerWidth;
    const ratio = e.clientX / width;

    if (this.readingMode() === 'webtoon') {
      this.hudVisible.update((v) => {
        if (v) this.settingsOpen.set(false);
        return !v;
      });
      return;
    }

    if (ratio < 0.3) {
      if (this.readingMode() === 'rtl') this.nextPage();
      else this.prevPage();
    } else if (ratio > 0.7) {
      if (this.readingMode() === 'rtl') this.prevPage();
      else this.nextPage();
    } else {
      this.hudVisible.update((v) => {
        if (v) this.settingsOpen.set(false);
        return !v;
      });
    }
  }

  onViewportScroll(): void {
    if (this.readingMode() !== 'webtoon') return;
    const el = this.viewportRef?.nativeElement;
    if (!el) return;

    // If user reached the bottom of the scroll container, mark the very last page
    if (el.scrollTop + el.clientHeight >= el.scrollHeight - 28 && this.pages().length > 0) {
      const lastIdx = this.pages().length - 1;
      if (this.currentPageIndex() !== lastIdx) {
        this.currentPageIndex.set(lastIdx);
      }
      this.scheduleSaveProgress();
      return;
    }

    const imgs = el.querySelectorAll<HTMLImageElement>('img[data-page-index]');
    const midY = el.getBoundingClientRect().top + el.clientHeight * 0.35;
    for (let i = 0; i < imgs.length; i++) {
      const rect = imgs[i].getBoundingClientRect();
      if (rect.bottom >= midY) {
        if (this.currentPageIndex() !== i) {
          this.currentPageIndex.set(i);
        }
        break;
      }
    }
    this.scheduleSaveProgress();
  }

  onScrub(e: Event): void {
    const idx = Number((e.target as HTMLInputElement).value);
    this.goToPage(idx);
  }

  goToPage(index: number): void {
    const total = this.pages().length;
    if (total === 0) return;
    const clamped = Math.min(Math.max(0, index), total - 1);
    this.currentPageIndex.set(clamped);

    if (this.readingMode() === 'webtoon') {
      const el = this.viewportRef?.nativeElement;
      const img = el?.querySelector<HTMLImageElement>(`img[data-page-index="${clamped}"]`);
      img?.scrollIntoView({ behavior: 'instant', block: 'start' });
    } else {
      this.viewportRef?.nativeElement?.scrollTo({ top: 0 });
    }
    this.scheduleSaveProgress();
  }

  nextPage(): void {
    if (this.currentPageIndex() < this.pages().length - 1) {
      this.goToPage(this.currentPageIndex() + 1);
    } else if (this.hasNextChapter()) {
      this.goAdjacentChapter(1);
    }
  }

  prevPage(): void {
    if (this.currentPageIndex() > 0) {
      this.goToPage(this.currentPageIndex() - 1);
    } else if (this.hasPrevChapter()) {
      this.goAdjacentChapter(-1);
    }
  }

  @HostListener('window:keydown', ['$event'])
  onKeyDown(e: KeyboardEvent): void {
    if (e.key === 'Escape') {
      this.closeReader();
      return;
    }
    if (e.key === 'h' || e.key === 'H') {
      this.hudVisible.update((v) => !v);
      return;
    }
    if (e.key === '+' || e.key === '=') {
      this.adjustZoom(0.15);
      return;
    }
    if (e.key === '-') {
      this.adjustZoom(-0.15);
      return;
    }
    if (e.key === '0') {
      this.resetZoom();
      return;
    }
    if (this.readingMode() !== 'webtoon') {
      if (e.key === 'ArrowRight') {
        e.preventDefault();
        if (this.readingMode() === 'rtl') this.prevPage();
        else this.nextPage();
      } else if (e.key === 'ArrowLeft') {
        e.preventDefault();
        if (this.readingMode() === 'rtl') this.nextPage();
        else this.prevPage();
      } else if (e.key === ' ') {
        e.preventDefault();
        this.nextPage();
      }
    }
  }

  private chapterIndex(): number {
    return this.chapters.findIndex((c) => c.id === this.chapter.id);
  }

  hasPrevChapter(): boolean {
    return this.chapterIndex() > 0;
  }

  hasNextChapter(): boolean {
    const idx = this.chapterIndex();
    return idx >= 0 && idx < this.chapters.length - 1;
  }

  nextChapterTitle(): string {
    const idx = this.chapterIndex();
    return idx >= 0 && idx < this.chapters.length - 1 ? this.chapters[idx + 1].title : '';
  }

  goAdjacentChapter(delta: number): void {
    const idx = this.chapterIndex();
    const target = this.chapters[idx + delta];
    if (target) {
      this.flushSaveProgress();
      this.chapterSelected.emit(target);
    }
  }

  private scheduleSaveProgress(): void {
    if (this.saveTimer) clearTimeout(this.saveTimer);
    this.saveTimer = setTimeout(() => this.flushSaveProgress(), 350);
  }

  private flushSaveProgress(): void {
    if (this.saveTimer) {
      clearTimeout(this.saveTimer);
      this.saveTimer = null;
    }
    if (!this.manga || !this.chapter || this.pages().length === 0) return;

    let scrollPercent = 0;
    const el = this.viewportRef?.nativeElement;
    if (el && el.scrollHeight > el.clientHeight) {
      scrollPercent = el.scrollTop / (el.scrollHeight - el.clientHeight);
    }

    const chIdx = this.chapterIndex();
    void this.wails
      .saveProgress({
        mangaId: this.manga.id,
        chapterId: this.chapter.id,
        chapterTitle: this.chapter.title,
        pageIndex: this.currentPageIndex(),
        totalPages: this.pages().length,
        scrollPercent,
        readingMode: this.readingMode(),
        zoomMode: this.zoomMode(),
        updatedAt: Math.floor(Date.now() / 1000),
        chapterIndex: chIdx >= 0 ? chIdx : undefined,
        totalChapters: this.chapters.length > 0 ? this.chapters.length : undefined,
      })
      .then(() => {
        this.savedLabel.set('Guardado');
        setTimeout(() => this.savedLabel.set(''), 1400);
      })
      .catch(() => {});
  }

  closeReader(): void {
    this.flushSaveProgress();
    this.closed.emit();
  }
}
