package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"ink/internal/cache"
	"ink/internal/db"
	"ink/internal/gdrive"
	"ink/internal/local"
	"ink/internal/models"
	"ink/internal/sources"

	wailsRuntime "github.com/wailsapp/wails/v2/pkg/runtime"
)

type App struct {
	ctx            context.Context
	store          *db.Store
	cache          *cache.Manager
	gdrive         *gdrive.Client
	registry       *sources.Registry
	anzmanga       *sources.AnzMangaSource
	mangadex       *sources.MangaDexSource
	prefetchMu     sync.Mutex
	prefetchCond   *sync.Cond
	prefetchQueue  []models.Chapter
	prefetchSeen   map[string]bool
	driveChCacheMu sync.RWMutex
	driveChCache   map[string][]models.Chapter
}

func NewApp() *App {
	return &App{}
}

func (a *App) startup(ctx context.Context) {
	a.ctx = ctx

	store, err := db.Open("")
	if err != nil {
		panic(fmt.Errorf("failed to open db: %w", err))
	}
	a.store = store

	cm, err := cache.New(store.DataDir())
	if err != nil {
		panic(fmt.Errorf("failed to init cache: %w", err))
	}
	a.cache = cm
	a.gdrive = gdrive.NewClient(store, cm)
	a.registry = sources.NewRegistry()

	settings, _ := store.GetSettings()
	a.anzmanga = sources.NewAnzManga()
	a.mangadex = sources.NewMangaDex(settings.MangaDexLanguages)
	a.registry.Register(a.anzmanga)
	a.registry.Register(a.mangadex)
	for _, feed := range settings.OPDSFeeds {
		a.registry.Register(sources.NewOPDS(feed, a.cache))
	}
	for _, cs := range settings.CustomSources {
		a.registry.Register(sources.NewCustomWeb(cs))
	}

	// Priority background offline prefetch queue (1 worker; active manga jumps to front)
	a.prefetchCond = sync.NewCond(&a.prefetchMu)
	a.prefetchQueue = []models.Chapter{}
	a.prefetchSeen = make(map[string]bool)
	a.driveChCache = make(map[string][]models.Chapter)
	go a.runPrefetchWorker(ctx)

	// Background checker for new chapters every 30 minutes
	go func() {
		time.Sleep(8 * time.Second)
		_, _ = a.CheckForNewChapters()
		ticker := time.NewTicker(30 * time.Minute)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				_, _ = a.CheckForNewChapters()
			}
		}
	}()
}

func (a *App) shutdown(ctx context.Context) {
	if a.store != nil {
		_ = a.store.Close()
	}
}

// ---------- Settings ----------

func (a *App) GetSettings() (models.AppSettings, error) {
	s, err := a.store.GetSettings()
	if err != nil {
		return s, err
	}
	s.GDriveConnected = a.gdrive.IsConnected()
	return s, nil
}

func (a *App) SaveSettings(settings models.AppSettings) (models.AppSettings, error) {
	if err := a.store.SaveSettings(settings); err != nil {
		return settings, err
	}
	a.mangadex.SetLanguages(settings.MangaDexLanguages)
	// Refresh OPDS and custom web sources
	for _, info := range a.registry.List() {
		if info.Type == "opds" || info.Type == "web" {
			a.registry.Unregister(info.ID)
		}
	}
	for _, feed := range settings.OPDSFeeds {
		a.registry.Register(sources.NewOPDS(feed, a.cache))
	}
	for _, cs := range settings.CustomSources {
		a.registry.Register(sources.NewCustomWeb(cs))
	}
	settings.GDriveConnected = a.gdrive.IsConnected()
	return settings, nil
}

// ---------- Local Library ----------

func (a *App) PickAndAddLocalFolder() ([]models.LibraryItem, error) {
	dir, err := wailsRuntime.OpenDirectoryDialog(a.ctx, wailsRuntime.OpenDialogOptions{
		Title: "Seleccionar carpeta de mangas",
	})
	if err != nil || dir == "" {
		return a.store.ListLibraryItems()
	}

	settings, err := a.store.GetSettings()
	if err != nil {
		return nil, err
	}
	exists := false
	for _, f := range settings.LocalFolders {
		if strings.EqualFold(filepath.Clean(f), filepath.Clean(dir)) {
			exists = true
			break
		}
	}
	if !exists {
		settings.LocalFolders = append(settings.LocalFolders, dir)
		_ = a.store.SaveSettings(settings)
	}

	return a.ScanLocalLibrary()
}

func (a *App) PickLocalFile() (*models.LibraryItem, error) {
	file, err := wailsRuntime.OpenFileDialog(a.ctx, wailsRuntime.OpenDialogOptions{
		Title: "Abrir archivo de manga (.cbz, .zip, .pdf)",
		Filters: []wailsRuntime.FileFilter{
			{DisplayName: "Mangas y Cómics (*.cbz;*.zip;*.pdf)", Pattern: "*.cbz;*.zip;*.pdf"},
		},
	})
	if err != nil || file == "" {
		return nil, err
	}
	format := local.DetectFormat(file)
	title := strings.TrimSuffix(filepath.Base(file), filepath.Ext(file))
	item := models.LibraryItem{
		ID:         fmt.Sprintf("local_file_%d", time.Now().UnixNano()),
		Title:      title,
		SourceType: "local",
		SourceID:   "local",
		PathOrID:   file,
		Format:     format,
		AddedAt:    time.Now().Unix(),
	}
	if format == "cbz" || format == "zip" {
		if pages, err := local.GetLocalPages(file, format); err == nil && len(pages) > 0 {
			item.CoverURL = pages[0].URL
		}
	}
	if err := a.store.UpsertLibraryItem(item); err != nil {
		return nil, err
	}
	return &item, nil
}

func (a *App) ScanLocalLibrary() ([]models.LibraryItem, error) {
	settings, err := a.store.GetSettings()
	if err != nil {
		return nil, err
	}
	for _, dir := range settings.LocalFolders {
		scanned, err := local.ScanFolder(dir)
		if err != nil {
			continue
		}
		for _, item := range scanned {
			_ = a.store.UpsertLibraryItem(item)
		}
	}
	// Also re-scan pinned Google Drive manga folder if connected
	if a.gdrive.IsConnected() && settings.GDriveRootFolderID != "" && settings.GDriveRootFolderID != "root" {
		if entries, err := a.gdrive.ListFolder(a.ctx, settings.GDriveRootFolderID); err == nil {
			now := time.Now().Unix()
			for _, e := range entries {
				if !e.IsFolder && e.Format != "cbz" && e.Format != "zip" && e.Format != "pdf" {
					continue
				}
				title := strings.TrimSuffix(e.Name, filepath.Ext(e.Name))
				_ = a.store.UpsertLibraryItem(models.LibraryItem{
					ID:         "gdrive_" + e.ID,
					Title:      title,
					SourceType: "gdrive",
					SourceID:   "gdrive",
					PathOrID:   e.ID,
					Format:     e.Format,
					AddedAt:    now,
				})
			}
		}
	}
	items, err := a.store.ListLibraryItems()
	if err != nil {
		return nil, err
	}
	// Backfill missing covers for Google Drive items in background
	missingDrive := []models.DriveEntry{}
	for _, it := range items {
		if it.SourceType == "gdrive" && it.CoverURL == "" {
			missingDrive = append(missingDrive, models.DriveEntry{
				ID:       it.PathOrID,
				Name:     it.Title,
				IsFolder: it.Format == "folder",
				Format:   it.Format,
			})
		}
	}
	if len(missingDrive) > 0 {
		a.fetchDriveCoversAsync(missingDrive)
	}
	return items, nil
}

func (a *App) GetLibrary() ([]models.LibraryItem, error) {
	return a.store.ListLibraryItems()
}

func (a *App) AddToLibrary(item models.LibraryItem) error {
	return a.store.UpsertLibraryItem(item)
}

func (a *App) RemoveFromLibrary(id string) error {
	return a.store.DeleteLibraryItem(id)
}

// ---------- Chapters & Pages ----------

func (a *App) GetChapters(item models.LibraryItem) ([]models.Chapter, error) {
	switch item.SourceType {
	case "local":
		return local.ListChapters(item.ID, item.PathOrID)
	case "gdrive":
		if item.Format == "folder" {
			a.driveChCacheMu.RLock()
			cached, ok := a.driveChCache[item.PathOrID]
			a.driveChCacheMu.RUnlock()
			if ok && len(cached) > 0 {
				// Refresh offline badges quickly and prioritize first 2 chapters of this manga
				out := make([]models.Chapter, len(cached))
				for i, c := range cached {
					if c.Format != "folder" {
						_, c.IsOffline = a.cache.Exists("gdrive", c.PathOrID, "."+c.Format)
					}
					out[i] = c
				}
				for i := len(out) - 1; i >= 0; i-- {
					if i < 2 {
						a.enqueueDrivePrefetch(out[i], true)
					}
				}
				return out, nil
			}
			chs, err := a.collectDriveChapters(item.ID, item.PathOrID, "", 0)
			if err == nil {
				a.driveChCacheMu.Lock()
				a.driveChCache[item.PathOrID] = chs
				a.driveChCacheMu.Unlock()
				for i := min(len(chs), 2) - 1; i >= 0; i-- {
					a.enqueueDrivePrefetch(chs[i], true)
				}
			}
			return chs, err
		}
		_, cached := a.cache.Exists("gdrive", item.PathOrID, "."+item.Format)
		return []models.Chapter{{
			ID:         item.PathOrID,
			MangaID:    item.ID,
			Title:      item.Title,
			Number:     1,
			SourceType: "gdrive",
			SourceID:   "gdrive",
			PathOrID:   item.PathOrID,
			Format:     item.Format,
			IsOffline:  cached,
		}}, nil
	default:
		src, err := a.registry.Get(item.SourceID)
		if err != nil {
			return nil, err
		}
		return src.GetChapters(a.ctx, item.PathOrID)
	}
}

func (a *App) collectDriveChapters(mangaID, folderID, prefix string, depth int) ([]models.Chapter, error) {
	entries, err := a.gdrive.ListFolder(a.ctx, folderID)
	if err != nil {
		return nil, err
	}

	chapters := []models.Chapter{}
	subfolders := []models.DriveEntry{}
	imageCount := 0

	for _, e := range entries {
		if e.Format == "image" {
			imageCount++
			continue
		}
		cleanName := strings.TrimSuffix(e.Name, filepath.Ext(e.Name))
		label := cleanName
		if prefix != "" {
			label = prefix + " / " + cleanName
		}
		if e.Format == "cbz" || e.Format == "zip" || e.Format == "pdf" {
			chapters = append(chapters, models.Chapter{
				ID:         e.ID,
				MangaID:    mangaID,
				Title:      label,
				SourceType: "gdrive",
				SourceID:   "gdrive",
				PathOrID:   e.ID,
				Format:     e.Format,
				IsOffline:  e.IsCached,
			})
		} else if e.IsFolder {
			subfolders = append(subfolders, e)
		}
	}

	if len(subfolders) > 0 && depth < 2 {
		// Fast check on first subfolder: if it holds loose page images directly,
		// then every sibling subfolder is already a chapter -> zero extra HTTP calls!
		sample, _ := a.gdrive.ListFolder(a.ctx, subfolders[0].ID)
		sampleHasNested := false
		for _, s := range sample {
			if s.IsFolder || s.Format == "cbz" || s.Format == "zip" || s.Format == "pdf" {
				sampleHasNested = true
				break
			}
		}

		if !sampleHasNested {
			for _, sf := range subfolders {
				label := sf.Name
				if prefix != "" {
					label = prefix + " / " + sf.Name
				}
				chapters = append(chapters, models.Chapter{
					ID:         sf.ID,
					MangaID:    mangaID,
					Title:      label,
					SourceType: "gdrive",
					SourceID:   "gdrive",
					PathOrID:   sf.ID,
					Format:     "folder",
				})
			}
		} else {
			// Nested volumes/archives: expand subfolders concurrently (8 workers)
			type subRes struct {
				idx int
				chs []models.Chapter
			}
			results := make([][]models.Chapter, len(subfolders))
			sem := make(chan struct{}, 8)
			var wg sync.WaitGroup
			for i, sf := range subfolders {
				idx := i
				entry := sf
				wg.Add(1)
				go func() {
					defer wg.Done()
					sem <- struct{}{}
					defer func() { <-sem }()
					label := entry.Name
					if prefix != "" {
						label = prefix + " / " + entry.Name
					}
					if sub, err := a.collectDriveChapters(mangaID, entry.ID, label, depth+1); err == nil {
						results[idx] = sub
					}
				}()
			}
			wg.Wait()
			for _, r := range results {
				chapters = append(chapters, r...)
			}
		}
	}

	if imageCount > 0 {
		title := prefix
		if title == "" {
			title = "Capítulo 1"
		}
		chapters = append([]models.Chapter{{
			ID:         folderID,
			MangaID:    mangaID,
			Title:      title,
			SourceType: "gdrive",
			SourceID:   "gdrive",
			PathOrID:   folderID,
			Format:     "folder",
			PageCount:  imageCount,
		}}, chapters...)
	}

	for i := range chapters {
		chapters[i].Number = float64(i + 1)
	}
	return chapters, nil
}

func (a *App) GetPages(chapter models.Chapter) ([]models.Page, error) {
	switch chapter.SourceType {
	case "local":
		return local.GetLocalPages(chapter.PathOrID, chapter.Format)
	case "gdrive":
		return a.gdrive.GetPages(a.ctx, chapter.PathOrID, chapter.Format)
	default:
		src, err := a.registry.Get(chapter.SourceID)
		if err != nil {
			return nil, err
		}
		return src.GetPages(a.ctx, chapter.PathOrID)
	}
}

// ---------- Reading Progress ----------

func (a *App) SaveProgress(progress models.ReadingProgress) error {
	return a.store.SaveProgress(progress)
}

func (a *App) GetChapterProgress(mangaID, chapterID string) (*models.ReadingProgress, error) {
	return a.store.GetChapterProgress(mangaID, chapterID)
}

func (a *App) GetLatestProgressMap() (map[string]models.ReadingProgress, error) {
	return a.store.ListAllLatestProgress()
}

// ---------- External Sources (MangaSource) ----------

func (a *App) ListSources() []models.SourceInfo {
	return a.registry.List()
}

func (a *App) SearchSource(sourceID, query string, page int) ([]models.MangaSearchResult, error) {
	src, err := a.registry.Get(sourceID)
	if err != nil {
		return nil, err
	}
	return src.Search(a.ctx, query, page)
}

func (a *App) AddOPDSFeed(name, feedURL, username, password string) ([]models.SourceInfo, error) {
	settings, err := a.store.GetSettings()
	if err != nil {
		return nil, err
	}
	feed := models.OPDSFeed{
		ID:       fmt.Sprintf("%d", time.Now().UnixNano()),
		Name:     strings.TrimSpace(name),
		URL:      strings.TrimSpace(feedURL),
		Username: username,
		Password: password,
	}
	settings.OPDSFeeds = append(settings.OPDSFeeds, feed)
	if _, err := a.SaveSettings(settings); err != nil {
		return nil, err
	}
	return a.registry.List(), nil
}

func (a *App) RemoveOPDSFeed(feedID string) ([]models.SourceInfo, error) {
	settings, err := a.store.GetSettings()
	if err != nil {
		return nil, err
	}
	cleanID := strings.TrimPrefix(feedID, "opds_")
	filtered := []models.OPDSFeed{}
	for _, f := range settings.OPDSFeeds {
		if f.ID != cleanID {
			filtered = append(filtered, f)
		}
	}
	settings.OPDSFeeds = filtered
	if _, err := a.SaveSettings(settings); err != nil {
		return nil, err
	}
	return a.registry.List(), nil
}

func (a *App) AddCustomSource(name, baseURL string) ([]models.SourceInfo, error) {
	settings, err := a.store.GetSettings()
	if err != nil {
		return nil, err
	}
	cs := models.CustomSource{
		ID:      fmt.Sprintf("%d", time.Now().UnixNano()),
		Name:    strings.TrimSpace(name),
		BaseURL: strings.TrimSpace(baseURL),
	}
	settings.CustomSources = append(settings.CustomSources, cs)
	if _, err := a.SaveSettings(settings); err != nil {
		return nil, err
	}
	return a.registry.List(), nil
}

func (a *App) RemoveCustomSource(sourceID string) ([]models.SourceInfo, error) {
	settings, err := a.store.GetSettings()
	if err != nil {
		return nil, err
	}
	cleanID := strings.TrimPrefix(sourceID, "web_")
	filtered := []models.CustomSource{}
	for _, cs := range settings.CustomSources {
		if cs.ID != cleanID {
			filtered = append(filtered, cs)
		}
	}
	settings.CustomSources = filtered
	if _, err := a.SaveSettings(settings); err != nil {
		return nil, err
	}
	return a.registry.List(), nil
}

// ---------- Google Drive ----------

func (a *App) OpenExternalURL(rawURL string) {
	if strings.HasPrefix(rawURL, "https://") || strings.HasPrefix(rawURL, "http://") {
		wailsRuntime.BrowserOpenURL(a.ctx, rawURL)
	}
}

func (a *App) ImportDriveCredentialsJSON() (models.AppSettings, error) {
	settings, err := a.store.GetSettings()
	if err != nil {
		return settings, err
	}
	file, err := wailsRuntime.OpenFileDialog(a.ctx, wailsRuntime.OpenDialogOptions{
		Title: "Seleccionar credentials.json de Google Cloud",
		Filters: []wailsRuntime.FileFilter{
			{DisplayName: "Credenciales Google OAuth (*.json)", Pattern: "*.json"},
		},
	})
	if err != nil || file == "" {
		return settings, err
	}
	data, err := os.ReadFile(file)
	if err != nil {
		return settings, err
	}
	clientID, clientSecret, err := gdrive.ParseCredentialsJSON(data)
	if err != nil {
		return settings, err
	}
	settings.GDriveClientID = clientID
	settings.GDriveClientSecret = clientSecret
	if err := a.store.SaveSettings(settings); err != nil {
		return settings, err
	}
	settings.GDriveConnected = a.gdrive.IsConnected()
	return settings, nil
}

func (a *App) ConnectGoogleDrive() error {
	settings, err := a.store.GetSettings()
	if err != nil {
		return err
	}
	clientID := strings.TrimSpace(settings.GDriveClientID)
	clientSecret := strings.TrimSpace(settings.GDriveClientSecret)
	defID, defSec := gdrive.LoadLocalCredentials()
	if clientID == "" {
		clientID = defID
	}
	if clientSecret == "" {
		clientSecret = defSec
	}
	return a.gdrive.Authorize(a.ctx, clientID, clientSecret, func(authURL string) {
		wailsRuntime.BrowserOpenURL(a.ctx, authURL)
	})
}

func (a *App) DisconnectGoogleDrive() error {
	return a.gdrive.Disconnect()
}

func (a *App) ListDriveFolder(folderID string) ([]models.DriveEntry, error) {
	return a.gdrive.ListFolder(a.ctx, folderID)
}

func fetchAniListCover(ctx context.Context, title string) string {
	q := strings.TrimSpace(title)
	if q == "" {
		return ""
	}
	payload := map[string]any{
		"query":     `query ($s: String) { Media(search: $s, type: MANGA) { coverImage { large } } }`,
		"variables": map[string]string{"s": q},
	}
	body, err := json.Marshal(payload)
	if err != nil {
		return ""
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://graphql.anilist.co", bytes.NewReader(body))
	if err != nil {
		return ""
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json")
	req.Header.Set("User-Agent", "InkMangaReader/0.1")

	client := &http.Client{Timeout: 12 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return ""
	}
	var out struct {
		Data struct {
			Media struct {
				CoverImage struct {
					Large string `json:"large"`
				} `json:"coverImage"`
			} `json:"Media"`
		} `json:"data"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		return ""
	}
	if out.Data.Media.CoverImage.Large == "" {
		return ""
	}
	return "/media/proxy?url=" + url.QueryEscape(out.Data.Media.CoverImage.Large)
}

func (a *App) resolveDriveCover(entry models.DriveEntry, title string) string {
	// 1. AniList GraphQL (fast, clean HD covers for 99% of manga, works reliably worldwide)
	if cover := fetchAniListCover(a.ctx, title); cover != "" {
		return cover
	}
	// 2. AnzManga fallback
	if a.anzmanga != nil && strings.TrimSpace(title) != "" {
		if res, err := a.anzmanga.Search(a.ctx, title, 1); err == nil && len(res) > 0 && res[0].CoverURL != "" {
			return res[0].CoverURL
		}
	}
	// 3. Drive image / PDF thumbnail / cached CBZ first page
	if cover := a.gdrive.FindCoverURL(a.ctx, entry); cover != "" {
		return cover
	}
	return ""
}

func (a *App) runPrefetchWorker(ctx context.Context) {
	go func() {
		<-ctx.Done()
		a.prefetchMu.Lock()
		a.prefetchCond.Broadcast()
		a.prefetchMu.Unlock()
	}()

	for {
		a.prefetchMu.Lock()
		for len(a.prefetchQueue) == 0 && ctx.Err() == nil {
			a.prefetchCond.Wait()
		}
		if ctx.Err() != nil {
			a.prefetchMu.Unlock()
			return
		}
		ch := a.prefetchQueue[0]
		a.prefetchQueue = a.prefetchQueue[1:]
		rem := len(a.prefetchQueue) + 1
		a.prefetchMu.Unlock()

		if ch.SourceType == "gdrive" && ch.Format != "" && ch.Format != "folder" {
			if _, already := a.cache.Exists("gdrive", ch.PathOrID, "."+ch.Format); !already {
				emit := func(pct int) {
					a.prefetchMu.Lock()
					left := len(a.prefetchQueue) + 1
					a.prefetchMu.Unlock()
					wailsRuntime.EventsEmit(a.ctx, "prefetch:status", map[string]any{
						"active":    true,
						"mangaId":   ch.MangaID,
						"current":   ch.Title,
						"percent":   pct,
						"remaining": left,
					})
				}
				emit(1)
				if cachedPath, err := a.gdrive.DownloadToCacheWithProgress(ctx, ch.PathOrID, ch.Format, emit); err == nil {
					if (ch.Format == "cbz" || ch.Format == "zip") && ch.MangaID != "" {
						if pages, err := local.GetLocalPages(cachedPath, ch.Format); err == nil && len(pages) > 0 {
							if items, err := a.store.ListLibraryItems(); err == nil {
								for _, it := range items {
									if it.ID == ch.MangaID && it.CoverURL == "" {
										it.CoverURL = pages[0].URL
										_ = a.store.UpsertLibraryItem(it)
										wailsRuntime.EventsEmit(a.ctx, "library:updated")
										break
									}
								}
							}
						}
					}
				}
			}
		}

		a.prefetchMu.Lock()
		rem = len(a.prefetchQueue)
		a.prefetchMu.Unlock()
		if rem == 0 {
			wailsRuntime.EventsEmit(a.ctx, "prefetch:status", map[string]any{
				"active":    false,
				"mangaId":   "",
				"current":   "",
				"percent":   0,
				"remaining": 0,
			})
		}
	}
}

func (a *App) enqueueDrivePrefetch(ch models.Chapter, highPriority bool) {
	if a.prefetchCond == nil || ch.SourceType != "gdrive" || ch.Format == "folder" || ch.Format == "" {
		return
	}
	if _, already := a.cache.Exists("gdrive", ch.PathOrID, "."+ch.Format); already {
		return
	}
	a.prefetchMu.Lock()
	defer a.prefetchMu.Unlock()

	if a.prefetchSeen[ch.PathOrID] {
		if highPriority {
			// Move existing queued item to the front of the priority queue
			for i, existing := range a.prefetchQueue {
				if existing.PathOrID == ch.PathOrID {
					a.prefetchQueue = append(a.prefetchQueue[:i], a.prefetchQueue[i+1:]...)
					a.prefetchQueue = append([]models.Chapter{ch}, a.prefetchQueue...)
					break
				}
			}
		}
		return
	}
	a.prefetchSeen[ch.PathOrID] = true
	if highPriority {
		a.prefetchQueue = append([]models.Chapter{ch}, a.prefetchQueue...)
	} else {
		a.prefetchQueue = append(a.prefetchQueue, ch)
	}
	a.prefetchCond.Signal()
}

func (a *App) prefetchDriveEntriesAsync(entries []models.DriveEntry) {
	go func() {
		for _, e := range entries {
			if e.Format == "cbz" || e.Format == "zip" || e.Format == "pdf" {
				a.enqueueDrivePrefetch(models.Chapter{
					ID:         e.ID,
					MangaID:    "gdrive_" + e.ID,
					Title:      strings.TrimSuffix(e.Name, filepath.Ext(e.Name)),
					SourceType: "gdrive",
					SourceID:   "gdrive",
					PathOrID:   e.ID,
					Format:     e.Format,
				}, false)
				continue
			}
			if e.IsFolder {
				chs, err := a.collectDriveChapters("gdrive_"+e.ID, e.ID, e.Name, 0)
				if err == nil && len(chs) > 0 {
					a.enqueueDrivePrefetch(chs[0], false)
				}
			}
		}
	}()
}

func (a *App) fetchDriveCoversAsync(entries []models.DriveEntry) {
	if len(entries) == 0 {
		return
	}
	go func() {
		// Keep concurrency gentle (2 workers + small pause) to respect MangaDex rate limits
		sem := make(chan struct{}, 2)
		var wg sync.WaitGroup
		for _, entry := range entries {
			e := entry
			wg.Add(1)
			go func() {
				defer wg.Done()
				sem <- struct{}{}
				defer func() {
					time.Sleep(550 * time.Millisecond)
					<-sem
				}()

				title := strings.TrimSuffix(e.Name, filepath.Ext(e.Name))
				cover := a.resolveDriveCover(e, title)
				if cover == "" {
					return
				}
				_ = a.store.UpsertLibraryItem(models.LibraryItem{
					ID:         "gdrive_" + e.ID,
					Title:      title,
					SourceType: "gdrive",
					SourceID:   "gdrive",
					PathOrID:   e.ID,
					Format:     e.Format,
					CoverURL:   cover,
					AddedAt:    time.Now().Unix(),
				})
				wailsRuntime.EventsEmit(a.ctx, "library:updated")
			}()
		}
		wg.Wait()
	}()
}

func (a *App) isDriveLibraryContainer(folderID string) (bool, []models.DriveEntry) {
	children, err := a.gdrive.ListFolder(a.ctx, folderID)
	if err != nil || len(children) == 0 {
		return false, nil
	}
	subfolders := []models.DriveEntry{}
	for _, ch := range children {
		if ch.Format == "image" || ch.Format == "cbz" || ch.Format == "zip" || ch.Format == "pdf" {
			// Direct images or chapter archives -> this folder itself is a single manga
			return false, children
		}
		if ch.IsFolder {
			subfolders = append(subfolders, ch)
		}
	}
	if len(subfolders) == 0 {
		return false, children
	}
	// Inspect first subfolder: if it contains archives or nested folders (not just loose page images),
	// then the parent folder is a library container (e.g. "Mangas" -> "Ao No Hako" -> "Tomo 1.cbz").
	grandChildren, err := a.gdrive.ListFolder(a.ctx, subfolders[0].ID)
	if err != nil {
		return false, children
	}
	for _, gc := range grandChildren {
		if gc.IsFolder || gc.Format == "cbz" || gc.Format == "zip" || gc.Format == "pdf" {
			return true, subfolders
		}
	}
	return false, children
}

func (a *App) AddDriveItemToLibrary(entry models.DriveEntry) ([]models.LibraryItem, error) {
	if entry.IsFolder {
		if isContainer, mangas := a.isDriveLibraryContainer(entry.ID); isContainer {
			// Remove any old container card if it existed, and import each manga individually
			_ = a.store.DeleteLibraryItem("gdrive_" + entry.ID)
			now := time.Now().Unix()
			for _, m := range mangas {
				title := strings.TrimSuffix(m.Name, filepath.Ext(m.Name))
				_ = a.store.UpsertLibraryItem(models.LibraryItem{
					ID:         "gdrive_" + m.ID,
					Title:      title,
					SourceType: "gdrive",
					SourceID:   "gdrive",
					PathOrID:   m.ID,
					Format:     m.Format,
					AddedAt:    now,
				})
			}
			a.fetchDriveCoversAsync(mangas)
			a.prefetchDriveEntriesAsync(mangas)
			return a.store.ListLibraryItems()
		}
	}

	title := strings.TrimSuffix(entry.Name, filepath.Ext(entry.Name))
	initialCover := ""
	if entry.ThumbnailURL != "" && !entry.IsFolder {
		initialCover = "/media/proxy?url=" + entry.ThumbnailURL
	}
	item := models.LibraryItem{
		ID:         "gdrive_" + entry.ID,
		Title:      title,
		SourceType: "gdrive",
		SourceID:   "gdrive",
		PathOrID:   entry.ID,
		Format:     entry.Format,
		CoverURL:   initialCover,
		AddedAt:    time.Now().Unix(),
	}
	if err := a.store.UpsertLibraryItem(item); err != nil {
		return nil, err
	}
	if initialCover == "" {
		a.fetchDriveCoversAsync([]models.DriveEntry{entry})
	}
	a.prefetchDriveEntriesAsync([]models.DriveEntry{entry})
	return a.store.ListLibraryItems()
}

func (a *App) ImportDriveFolderToLibrary(folderID string) ([]models.LibraryItem, error) {
	_ = a.store.DeleteLibraryItem("gdrive_" + folderID)
	entries, err := a.gdrive.ListFolder(a.ctx, folderID)
	if err != nil {
		return nil, err
	}
	toFetch := []models.DriveEntry{}
	now := time.Now().Unix()
	for _, e := range entries {
		if !e.IsFolder && e.Format != "cbz" && e.Format != "zip" && e.Format != "pdf" {
			continue
		}
		title := strings.TrimSuffix(e.Name, filepath.Ext(e.Name))
		item := models.LibraryItem{
			ID:         "gdrive_" + e.ID,
			Title:      title,
			SourceType: "gdrive",
			SourceID:   "gdrive",
			PathOrID:   e.ID,
			Format:     e.Format,
			AddedAt:    now,
		}
		_ = a.store.UpsertLibraryItem(item)
		toFetch = append(toFetch, e)
	}
	a.fetchDriveCoversAsync(toFetch)
	a.prefetchDriveEntriesAsync(toFetch)
	return a.store.ListLibraryItems()
}

func (a *App) CacheDriveFile(fileID, format string) (string, error) {
	return a.gdrive.DownloadToCache(a.ctx, fileID, format)
}

func (a *App) ReadDriveSyncJSON() (string, error) {
	return a.gdrive.ReadSyncJSON(a.ctx)
}

func (a *App) WriteDriveSyncJSON(payload string) error {
	return a.gdrive.WriteSyncJSON(a.ctx, payload)
}

// ---------- Cache ----------

func (a *App) GetCacheStats() (models.CacheStats, error) {
	return a.cache.Stats()
}

func (a *App) ClearCache() error {
	return a.cache.Clear()
}

// ---------- New Chapter Notifications ----------

func (a *App) GetChapterUpdates() (map[string]models.ChapterUpdate, error) {
	return a.store.ListChapterUpdates()
}

func (a *App) MarkMangaSeen(mangaID string) error {
	return a.store.ClearNewChapters(mangaID)
}

func (a *App) CheckForNewChapters() ([]models.ChapterUpdate, error) {
	items, err := a.store.ListLibraryItems()
	if err != nil {
		return nil, err
	}
	updates := []models.ChapterUpdate{}
	now := time.Now().Unix()

	for _, it := range items {
		if it.SourceType == "local" || it.SourceType == "gdrive" {
			continue
		}
		chs, err := a.GetChapters(it)
		if err != nil || len(chs) == 0 {
			continue
		}
		latestTitle := chs[len(chs)-1].Title
		prev, _ := a.store.GetChapterTracker(it.ID)
		if prev == nil {
			// First time tracking this manga: establish baseline without false alert
			_ = a.store.UpsertChapterTracker(models.ChapterUpdate{
				MangaID:       it.ID,
				MangaTitle:    it.Title,
				KnownCount:    len(chs),
				NewCount:      0,
				LatestChapter: latestTitle,
				CheckedAt:     now,
			})
			continue
		}
		diff := len(chs) - prev.KnownCount
		if diff > 0 {
			u := models.ChapterUpdate{
				MangaID:       it.ID,
				MangaTitle:    it.Title,
				KnownCount:    len(chs),
				NewCount:      prev.NewCount + diff,
				LatestChapter: latestTitle,
				CheckedAt:     now,
			}
			_ = a.store.UpsertChapterTracker(u)
			updates = append(updates, u)
		} else {
			prev.CheckedAt = now
			prev.LatestChapter = latestTitle
			_ = a.store.UpsertChapterTracker(*prev)
		}
	}

	if len(updates) > 0 {
		wailsRuntime.EventsEmit(a.ctx, "chapters:updates", updates)
	}
	return updates, nil
}
