package models

type LibraryItem struct {
	ID          string `json:"id"`
	Title       string `json:"title"`
	SourceType  string `json:"sourceType"`  // "local", "gdrive", "mangadex", "opds"
	SourceID    string `json:"sourceId"`    // e.g. "local", "gdrive", "mangadex", opds feed id
	PathOrID    string `json:"pathOrId"`    // local path, drive file/folder id, or remote manga id
	Format      string `json:"format"`      // "folder", "cbz", "zip", "pdf", "remote"
	CoverURL    string `json:"coverUrl"`
	Description string `json:"description"`
	Author      string `json:"author"`
	AddedAt     int64  `json:"addedAt"`
	LastReadAt  int64  `json:"lastReadAt"`
}

type Chapter struct {
	ID         string  `json:"id"`
	MangaID    string  `json:"mangaId"`
	Title      string  `json:"title"`
	Number     float64 `json:"number"`
	Volume     string  `json:"volume"`
	Language   string  `json:"language"`
	SourceType string  `json:"sourceType"` // "local", "gdrive", "mangadex", "opds"
	SourceID   string  `json:"sourceId"`
	PathOrID   string  `json:"pathOrId"`
	Format     string  `json:"format"` // "folder", "cbz", "zip", "pdf", "remote"
	PageCount  int     `json:"pageCount"`
	IsOffline  bool    `json:"isOffline"`
}

type Page struct {
	Index  int    `json:"index"`
	URL    string `json:"url"`
	Format string `json:"format"` // "image" or "pdf"
	Name   string `json:"name"`
}

type ReadingProgress struct {
	MangaID       string  `json:"mangaId"`
	ChapterID     string  `json:"chapterId"`
	ChapterTitle  string  `json:"chapterTitle"`
	PageIndex     int     `json:"pageIndex"`
	TotalPages    int     `json:"totalPages"`
	ScrollPercent float64 `json:"scrollPercent"`
	ReadingMode   string  `json:"readingMode"` // "webtoon", "rtl", "ltr"
	ZoomMode      string  `json:"zoomMode"`    // "fit-width", "fit-height", "original"
	UpdatedAt     int64   `json:"updatedAt"`
}

type OPDSFeed struct {
	ID       string `json:"id"`
	Name     string `json:"name"`
	URL      string `json:"url"`
	Username string `json:"username"`
	Password string `json:"password"`
}

type CustomSource struct {
	ID      string `json:"id"`
	Name    string `json:"name"`
	BaseURL string `json:"baseUrl"`
}

type AppSettings struct {
	Theme                string         `json:"theme"`              // "dark", "light"
	DefaultReadingMode   string         `json:"defaultReadingMode"` // "webtoon", "rtl", "ltr"
	DefaultZoomMode      string         `json:"defaultZoomMode"`    // "fit-width", "fit-height", "original"
	LocalFolders         []string       `json:"localFolders"`
	GDriveClientID       string         `json:"gdriveClientId"`
	GDriveClientSecret   string         `json:"gdriveClientSecret"`
	GDriveConnected      bool           `json:"gdriveConnected"`
	GDriveRootFolderID   string         `json:"gdriveRootFolderId"`
	GDriveRootFolderName string         `json:"gdriveRootFolderName"`
	MangaDexLanguages    []string       `json:"mangadexLanguages"`
	OPDSFeeds            []OPDSFeed     `json:"opdsFeeds"`
	CustomSources        []CustomSource `json:"customSources"`
}

type DriveEntry struct {
	ID           string `json:"id"`
	Name         string `json:"name"`
	MimeType     string `json:"mimeType"`
	IsFolder     bool   `json:"isFolder"`
	Size         int64  `json:"size"`
	ModifiedTime string `json:"modifiedTime"`
	Format       string `json:"format"` // "folder", "cbz", "zip", "pdf", "image", "other"
	IsCached     bool   `json:"isCached"`
	ThumbnailURL string `json:"thumbnailUrl"`
}

type SourceInfo struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	Type        string `json:"type"` // "mangadex", "opds"
	Description string `json:"description"`
	BaseURL     string `json:"baseUrl"`
}

type MangaSearchResult struct {
	ID          string   `json:"id"`
	SourceID    string   `json:"sourceId"`
	SourceType  string   `json:"sourceType"`
	Title       string   `json:"title"`
	Description string   `json:"description"`
	CoverURL    string   `json:"coverUrl"`
	Author      string   `json:"author"`
	Status      string   `json:"status"`
	Tags        []string `json:"tags"`
}

type CacheStats struct {
	TotalFiles int    `json:"totalFiles"`
	TotalBytes int64  `json:"totalBytes"`
	CacheDir   string `json:"cacheDir"`
}

type ChapterUpdate struct {
	MangaID       string `json:"mangaId"`
	MangaTitle    string `json:"mangaTitle"`
	KnownCount    int    `json:"knownCount"`
	NewCount      int    `json:"newCount"`
	LatestChapter string `json:"latestChapter"`
	CheckedAt     int64  `json:"checkedAt"`
}
