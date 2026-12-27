package db

import (
	"database/sql"
	"encoding/json"
	"os"
	"path/filepath"
	"time"

	"ink/internal/models"

	_ "modernc.org/sqlite"
)

type Store struct {
	db      *sql.DB
	dataDir string
}

func DefaultDataDir() (string, error) {
	cfgDir, err := os.UserConfigDir()
	if err != nil {
		return "", err
	}
	dir := filepath.Join(cfgDir, "Ink")
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return "", err
	}
	return dir, nil
}

func Open(dataDir string) (*Store, error) {
	if dataDir == "" {
		var err error
		dataDir, err = DefaultDataDir()
		if err != nil {
			return nil, err
		}
	}
	if err := os.MkdirAll(dataDir, 0o755); err != nil {
		return nil, err
	}

	dbPath := filepath.Join(dataDir, "ink.db")
	sqlDB, err := sql.Open("sqlite", dbPath+"?_pragma=journal_mode(WAL)&_pragma=busy_timeout(5000)")
	if err != nil {
		return nil, err
	}

	s := &Store{db: sqlDB, dataDir: dataDir}
	if err := s.migrate(); err != nil {
		_ = sqlDB.Close()
		return nil, err
	}
	return s, nil
}

func (s *Store) Close() error {
	if s.db != nil {
		return s.db.Close()
	}
	return nil
}

func (s *Store) DataDir() string {
	return s.dataDir
}

func (s *Store) migrate() error {
	schema := `
CREATE TABLE IF NOT EXISTS kv_store (
	key TEXT PRIMARY KEY,
	value TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS library_items (
	id TEXT PRIMARY KEY,
	title TEXT NOT NULL,
	source_type TEXT NOT NULL,
	source_id TEXT NOT NULL,
	path_or_id TEXT NOT NULL,
	format TEXT NOT NULL,
	cover_url TEXT NOT NULL DEFAULT '',
	description TEXT NOT NULL DEFAULT '',
	author TEXT NOT NULL DEFAULT '',
	added_at INTEGER NOT NULL,
	last_read_at INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS reading_progress (
	manga_id TEXT NOT NULL,
	chapter_id TEXT NOT NULL,
	chapter_title TEXT NOT NULL DEFAULT '',
	page_index INTEGER NOT NULL DEFAULT 0,
	total_pages INTEGER NOT NULL DEFAULT 0,
	scroll_percent REAL NOT NULL DEFAULT 0,
	reading_mode TEXT NOT NULL DEFAULT 'webtoon',
	zoom_mode TEXT NOT NULL DEFAULT 'fit-width',
	updated_at INTEGER NOT NULL,
	PRIMARY KEY (manga_id, chapter_id)
);

CREATE INDEX IF NOT EXISTS idx_progress_manga ON reading_progress(manga_id, updated_at DESC);

CREATE TABLE IF NOT EXISTS chapter_tracker (
	manga_id TEXT PRIMARY KEY,
	manga_title TEXT NOT NULL DEFAULT '',
	known_count INTEGER NOT NULL DEFAULT 0,
	new_count INTEGER NOT NULL DEFAULT 0,
	latest_chapter TEXT NOT NULL DEFAULT '',
	checked_at INTEGER NOT NULL DEFAULT 0
);
`
	_, err := s.db.Exec(schema)
	return err
}

func (s *Store) GetKV(key string) (string, error) {
	var val string
	err := s.db.QueryRow(`SELECT value FROM kv_store WHERE key = ?`, key).Scan(&val)
	if err == sql.ErrNoRows {
		return "", nil
	}
	return val, err
}

func (s *Store) SetKV(key, val string) error {
	_, err := s.db.Exec(
		`INSERT INTO kv_store(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value`,
		key, val,
	)
	return err
}

func (s *Store) DeleteKV(key string) error {
	_, err := s.db.Exec(`DELETE FROM kv_store WHERE key = ?`, key)
	return err
}

func (s *Store) GetSettings() (models.AppSettings, error) {
	def := models.AppSettings{
		Theme:              "dark",
		DefaultReadingMode: "webtoon",
		DefaultZoomMode:    "fit-width",
		LocalFolders:       []string{},
		MangaDexLanguages:  []string{"es", "es-la", "en"},
		OPDSFeeds:          []models.OPDSFeed{},
	}
	raw, err := s.GetKV("app_settings")
	if err != nil || raw == "" {
		return def, err
	}
	var out models.AppSettings
	if err := json.Unmarshal([]byte(raw), &out); err != nil {
		return def, nil
	}
	if out.Theme == "" {
		out.Theme = "dark"
	}
	if out.DefaultReadingMode == "" {
		out.DefaultReadingMode = "webtoon"
	}
	if out.DefaultZoomMode == "" {
		out.DefaultZoomMode = "fit-width"
	}
	if out.LocalFolders == nil {
		out.LocalFolders = []string{}
	}
	if len(out.MangaDexLanguages) == 0 {
		out.MangaDexLanguages = []string{"es", "es-la", "en"}
	}
	if out.OPDSFeeds == nil {
		out.OPDSFeeds = []models.OPDSFeed{}
	}
	return out, nil
}

func (s *Store) SaveSettings(settings models.AppSettings) error {
	raw, err := json.Marshal(settings)
	if err != nil {
		return err
	}
	return s.SetKV("app_settings", string(raw))
}

func (s *Store) UpsertLibraryItem(item models.LibraryItem) error {
	if item.AddedAt == 0 {
		item.AddedAt = time.Now().Unix()
	}
	_, err := s.db.Exec(`
		INSERT INTO library_items (id, title, source_type, source_id, path_or_id, format, cover_url, description, author, added_at, last_read_at)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT(id) DO UPDATE SET
			title = excluded.title,
			source_type = excluded.source_type,
			source_id = excluded.source_id,
			path_or_id = excluded.path_or_id,
			format = excluded.format,
			cover_url = CASE WHEN excluded.cover_url != '' THEN excluded.cover_url ELSE library_items.cover_url END,
			description = CASE WHEN excluded.description != '' THEN excluded.description ELSE library_items.description END,
			author = CASE WHEN excluded.author != '' THEN excluded.author ELSE library_items.author END
	`, item.ID, item.Title, item.SourceType, item.SourceID, item.PathOrID, item.Format, item.CoverURL, item.Description, item.Author, item.AddedAt, item.LastReadAt)
	return err
}

func (s *Store) DeleteLibraryItem(id string) error {
	_, err := s.db.Exec(`DELETE FROM library_items WHERE id = ?`, id)
	return err
}

func (s *Store) ListLibraryItems() ([]models.LibraryItem, error) {
	rows, err := s.db.Query(`
		SELECT id, title, source_type, source_id, path_or_id, format, cover_url, description, author, added_at, last_read_at
		FROM library_items
		ORDER BY CASE WHEN last_read_at > 0 THEN last_read_at ELSE added_at END DESC
	`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	items := []models.LibraryItem{}
	for rows.Next() {
		var it models.LibraryItem
		if err := rows.Scan(&it.ID, &it.Title, &it.SourceType, &it.SourceID, &it.PathOrID, &it.Format, &it.CoverURL, &it.Description, &it.Author, &it.AddedAt, &it.LastReadAt); err != nil {
			return nil, err
		}
		items = append(items, it)
	}
	return items, rows.Err()
}

func (s *Store) SaveProgress(p models.ReadingProgress) error {
	if p.UpdatedAt == 0 {
		p.UpdatedAt = time.Now().Unix()
	}
	_, err := s.db.Exec(`
		INSERT INTO reading_progress (manga_id, chapter_id, chapter_title, page_index, total_pages, scroll_percent, reading_mode, zoom_mode, updated_at)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
		ON CONFLICT(manga_id, chapter_id) DO UPDATE SET
			chapter_title = excluded.chapter_title,
			page_index = excluded.page_index,
			total_pages = excluded.total_pages,
			scroll_percent = excluded.scroll_percent,
			reading_mode = excluded.reading_mode,
			zoom_mode = excluded.zoom_mode,
			updated_at = excluded.updated_at
	`, p.MangaID, p.ChapterID, p.ChapterTitle, p.PageIndex, p.TotalPages, p.ScrollPercent, p.ReadingMode, p.ZoomMode, p.UpdatedAt)
	if err != nil {
		return err
	}
	_, _ = s.db.Exec(`UPDATE library_items SET last_read_at = ? WHERE id = ?`, p.UpdatedAt, p.MangaID)
	return nil
}

func (s *Store) GetChapterProgress(mangaID, chapterID string) (*models.ReadingProgress, error) {
	var p models.ReadingProgress
	err := s.db.QueryRow(`
		SELECT manga_id, chapter_id, chapter_title, page_index, total_pages, scroll_percent, reading_mode, zoom_mode, updated_at
		FROM reading_progress
		WHERE manga_id = ? AND chapter_id = ?
	`, mangaID, chapterID).Scan(
		&p.MangaID, &p.ChapterID, &p.ChapterTitle, &p.PageIndex, &p.TotalPages, &p.ScrollPercent, &p.ReadingMode, &p.ZoomMode, &p.UpdatedAt,
	)
	if err == sql.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &p, nil
}

func (s *Store) GetLatestProgressForManga(mangaID string) (*models.ReadingProgress, error) {
	var p models.ReadingProgress
	err := s.db.QueryRow(`
		SELECT manga_id, chapter_id, chapter_title, page_index, total_pages, scroll_percent, reading_mode, zoom_mode, updated_at
		FROM reading_progress
		WHERE manga_id = ?
		ORDER BY updated_at DESC
		LIMIT 1
	`, mangaID).Scan(
		&p.MangaID, &p.ChapterID, &p.ChapterTitle, &p.PageIndex, &p.TotalPages, &p.ScrollPercent, &p.ReadingMode, &p.ZoomMode, &p.UpdatedAt,
	)
	if err == sql.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &p, nil
}

func (s *Store) ListAllLatestProgress() (map[string]models.ReadingProgress, error) {
	rows, err := s.db.Query(`
		SELECT rp.manga_id, rp.chapter_id, rp.chapter_title, rp.page_index, rp.total_pages, rp.scroll_percent, rp.reading_mode, rp.zoom_mode, rp.updated_at
		FROM reading_progress rp
		INNER JOIN (
			SELECT manga_id, MAX(updated_at) AS max_u
			FROM reading_progress
			GROUP BY manga_id
		) latest ON rp.manga_id = latest.manga_id AND rp.updated_at = latest.max_u
	`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	res := make(map[string]models.ReadingProgress)
	for rows.Next() {
		var p models.ReadingProgress
		if err := rows.Scan(&p.MangaID, &p.ChapterID, &p.ChapterTitle, &p.PageIndex, &p.TotalPages, &p.ScrollPercent, &p.ReadingMode, &p.ZoomMode, &p.UpdatedAt); err != nil {
			return nil, err
		}
		res[p.MangaID] = p
	}
	return res, rows.Err()
}

func (s *Store) GetChapterTracker(mangaID string) (*models.ChapterUpdate, error) {
	var u models.ChapterUpdate
	err := s.db.QueryRow(`
		SELECT manga_id, manga_title, known_count, new_count, latest_chapter, checked_at
		FROM chapter_tracker WHERE manga_id = ?
	`, mangaID).Scan(&u.MangaID, &u.MangaTitle, &u.KnownCount, &u.NewCount, &u.LatestChapter, &u.CheckedAt)
	if err == sql.ErrNoRows {
		return nil, nil
	}
	if err != nil {
		return nil, err
	}
	return &u, nil
}

func (s *Store) UpsertChapterTracker(u models.ChapterUpdate) error {
	_, err := s.db.Exec(`
		INSERT INTO chapter_tracker (manga_id, manga_title, known_count, new_count, latest_chapter, checked_at)
		VALUES (?, ?, ?, ?, ?, ?)
		ON CONFLICT(manga_id) DO UPDATE SET
			manga_title = excluded.manga_title,
			known_count = excluded.known_count,
			new_count = excluded.new_count,
			latest_chapter = excluded.latest_chapter,
			checked_at = excluded.checked_at
	`, u.MangaID, u.MangaTitle, u.KnownCount, u.NewCount, u.LatestChapter, u.CheckedAt)
	return err
}

func (s *Store) ClearNewChapters(mangaID string) error {
	_, err := s.db.Exec(`UPDATE chapter_tracker SET new_count = 0 WHERE manga_id = ?`, mangaID)
	return err
}

func (s *Store) ListChapterUpdates() (map[string]models.ChapterUpdate, error) {
	rows, err := s.db.Query(`
		SELECT manga_id, manga_title, known_count, new_count, latest_chapter, checked_at
		FROM chapter_tracker WHERE new_count > 0
	`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	res := make(map[string]models.ChapterUpdate)
	for rows.Next() {
		var u models.ChapterUpdate
		if err := rows.Scan(&u.MangaID, &u.MangaTitle, &u.KnownCount, &u.NewCount, &u.LatestChapter, &u.CheckedAt); err != nil {
			return nil, err
		}
		res[u.MangaID] = u
	}
	return res, rows.Err()
}
