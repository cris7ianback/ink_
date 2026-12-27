package local

import (
	"archive/zip"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"unicode"

	"ink/internal/models"
)

var imageExts = map[string]bool{
	".jpg":  true,
	".jpeg": true,
	".png":  true,
	".webp": true,
	".gif":  true,
	".avif": true,
	".bmp":  true,
}

func IsImageExt(name string) bool {
	return imageExts[strings.ToLower(filepath.Ext(name))]
}

func DetectFormat(path string) string {
	info, err := os.Stat(path)
	if err == nil && info.IsDir() {
		return "folder"
	}
	switch strings.ToLower(filepath.Ext(path)) {
	case ".cbz":
		return "cbz"
	case ".zip":
		return "zip"
	case ".pdf":
		return "pdf"
	default:
		if IsImageExt(path) {
			return "image"
		}
		return ""
	}
}

func stableID(prefix, path string) string {
	clean := filepath.Clean(path)
	sum := sha256.Sum256([]byte(strings.ToLower(clean)))
	return prefix + "_" + hex.EncodeToString(sum[:10])
}

// ScanFolder scans a root folder and returns discovered manga items (folders, cbz, zip, pdf).
func ScanFolder(root string) ([]models.LibraryItem, error) {
	entries, err := os.ReadDir(root)
	if err != nil {
		return nil, err
	}

	items := []models.LibraryItem{}
	hasDirectImages := false

	for _, e := range entries {
		name := e.Name()
		if strings.HasPrefix(name, ".") {
			continue
		}
		fullPath := filepath.Join(root, name)
		if e.IsDir() {
			if dirHasReadableContent(fullPath) {
				cover := findCoverURL(fullPath, "folder")
				items = append(items, models.LibraryItem{
					ID:         stableID("local", fullPath),
					Title:      name,
					SourceType: "local",
					SourceID:   "local",
					PathOrID:   fullPath,
					Format:     "folder",
					CoverURL:   cover,
				})
			}
		} else {
			ext := strings.ToLower(filepath.Ext(name))
			switch ext {
			case ".cbz", ".zip", ".pdf":
				format := strings.TrimPrefix(ext, ".")
				title := strings.TrimSuffix(name, filepath.Ext(name))
				items = append(items, models.LibraryItem{
					ID:         stableID("local", fullPath),
					Title:      title,
					SourceType: "local",
					SourceID:   "local",
					PathOrID:   fullPath,
					Format:     format,
					CoverURL:   findCoverURL(fullPath, format),
				})
			default:
				if IsImageExt(name) {
					hasDirectImages = true
				}
			}
		}
	}

	// If the root folder itself contains images directly, include it as a manga item.
	if hasDirectImages && len(items) == 0 {
		items = append(items, models.LibraryItem{
			ID:         stableID("local", root),
			Title:      filepath.Base(root),
			SourceType: "local",
			SourceID:   "local",
			PathOrID:   root,
			Format:     "folder",
			CoverURL:   findCoverURL(root, "folder"),
		})
	}

	sort.Slice(items, func(i, j int) bool {
		return NaturalLess(items[i].Title, items[j].Title)
	})
	return items, nil
}

func dirHasReadableContent(dir string) bool {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return false
	}
	for _, e := range entries {
		if strings.HasPrefix(e.Name(), ".") {
			continue
		}
		if e.IsDir() {
			subEntries, err := os.ReadDir(filepath.Join(dir, e.Name()))
			if err == nil {
				for _, se := range subEntries {
					if !se.IsDir() && (IsImageExt(se.Name()) || isArchiveOrPDF(se.Name())) {
						return true
					}
				}
			}
		} else if IsImageExt(e.Name()) || isArchiveOrPDF(e.Name()) {
			return true
		}
	}
	return false
}

func isArchiveOrPDF(name string) bool {
	ext := strings.ToLower(filepath.Ext(name))
	return ext == ".cbz" || ext == ".zip" || ext == ".pdf"
}

func findCoverURL(path, format string) string {
	switch format {
	case "cbz", "zip":
		entries, err := ListZipImages(path)
		if err == nil && len(entries) > 0 {
			return fmt.Sprintf("/media/zip?path=%s&entry=%s", url.QueryEscape(path), url.QueryEscape(entries[0]))
		}
	case "folder":
		imgs, err := ListFolderImages(path)
		if err == nil && len(imgs) > 0 {
			return fmt.Sprintf("/media/file?path=%s", url.QueryEscape(imgs[0]))
		}
		// Check first subfolder or archive inside folder
		chapters, err := ListChapters("tmp", path)
		if err == nil && len(chapters) > 0 {
			ch := chapters[0]
			if ch.Format == "cbz" || ch.Format == "zip" {
				return findCoverURL(ch.PathOrID, ch.Format)
			}
			if ch.Format == "folder" {
				subImgs, err := ListFolderImages(ch.PathOrID)
				if err == nil && len(subImgs) > 0 {
					return fmt.Sprintf("/media/file?path=%s", url.QueryEscape(subImgs[0]))
				}
			}
		}
	}
	return ""
}

// ListChapters lists chapters inside a local manga (single archive/pdf, folder of images, or folder of sub-chapters).
func ListChapters(mangaID, path string) ([]models.Chapter, error) {
	info, err := os.Stat(path)
	if err != nil {
		return nil, err
	}

	if !info.IsDir() {
		format := DetectFormat(path)
		title := strings.TrimSuffix(filepath.Base(path), filepath.Ext(path))
		count := 0
		if format == "cbz" || format == "zip" {
			if imgs, err := ListZipImages(path); err == nil {
				count = len(imgs)
			}
		}
		return []models.Chapter{{
			ID:         stableID("ch", path),
			MangaID:    mangaID,
			Title:      title,
			Number:     1,
			SourceType: "local",
			SourceID:   "local",
			PathOrID:   path,
			Format:     format,
			PageCount:  count,
			IsOffline:  true,
		}}, nil
	}

	entries, err := os.ReadDir(path)
	if err != nil {
		return nil, err
	}

	chapters := []models.Chapter{}
	directImages := 0

	for _, e := range entries {
		name := e.Name()
		if strings.HasPrefix(name, ".") {
			continue
		}
		full := filepath.Join(path, name)
		if e.IsDir() {
			imgs, _ := ListFolderImages(full)
			if len(imgs) > 0 {
				chapters = append(chapters, models.Chapter{
					ID:         stableID("ch", full),
					MangaID:    mangaID,
					Title:      name,
					SourceType: "local",
					SourceID:   "local",
					PathOrID:   full,
					Format:     "folder",
					PageCount:  len(imgs),
					IsOffline:  true,
				})
			}
		} else if isArchiveOrPDF(name) {
			format := DetectFormat(full)
			count := 0
			if format == "cbz" || format == "zip" {
				if imgs, err := ListZipImages(full); err == nil {
					count = len(imgs)
				}
			}
			chapters = append(chapters, models.Chapter{
				ID:         stableID("ch", full),
				MangaID:    mangaID,
				Title:      strings.TrimSuffix(name, filepath.Ext(name)),
				SourceType: "local",
				SourceID:   "local",
				PathOrID:   full,
				Format:     format,
				PageCount:  count,
				IsOffline:  true,
			})
		} else if IsImageExt(name) {
			directImages++
		}
	}

	if directImages > 0 {
		chapters = append(chapters, models.Chapter{
			ID:         stableID("ch", path),
			MangaID:    mangaID,
			Title:      filepath.Base(path),
			SourceType: "local",
			SourceID:   "local",
			PathOrID:   path,
			Format:     "folder",
			PageCount:  directImages,
			IsOffline:  true,
		})
	}

	sort.Slice(chapters, func(i, j int) bool {
		return NaturalLess(chapters[i].Title, chapters[j].Title)
	})
	for i := range chapters {
		chapters[i].Number = float64(i + 1)
	}
	return chapters, nil
}

func ListFolderImages(dir string) ([]string, error) {
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	imgs := []string{}
	for _, e := range entries {
		if !e.IsDir() && IsImageExt(e.Name()) {
			imgs = append(imgs, filepath.Join(dir, e.Name()))
		}
	}
	sort.Slice(imgs, func(i, j int) bool {
		return NaturalLess(filepath.Base(imgs[i]), filepath.Base(imgs[j]))
	})
	return imgs, nil
}

func ListZipImages(zipPath string) ([]string, error) {
	r, err := zip.OpenReader(zipPath)
	if err != nil {
		return nil, err
	}
	defer r.Close()

	names := []string{}
	for _, f := range r.File {
		if f.FileInfo().IsDir() {
			continue
		}
		if strings.Contains(f.Name, "__MACOSX/") || strings.HasPrefix(filepath.Base(f.Name), ".") {
			continue
		}
		if IsImageExt(f.Name) {
			names = append(names, f.Name)
		}
	}
	sort.Slice(names, func(i, j int) bool {
		return NaturalLess(names[i], names[j])
	})
	return names, nil
}

func ReadZipEntry(zipPath, entryName string) ([]byte, error) {
	r, err := zip.OpenReader(zipPath)
	if err != nil {
		return nil, err
	}
	defer r.Close()

	for _, f := range r.File {
		if f.Name == entryName {
			rc, err := f.Open()
			if err != nil {
				return nil, err
			}
			defer rc.Close()
			return io.ReadAll(rc)
		}
	}
	return nil, os.ErrNotExist
}

func GetLocalPages(path, format string) ([]models.Page, error) {
	if format == "" {
		format = DetectFormat(path)
	}
	switch format {
	case "folder":
		imgs, err := ListFolderImages(path)
		if err != nil {
			return nil, err
		}
		pages := make([]models.Page, len(imgs))
		for i, img := range imgs {
			pages[i] = models.Page{
				Index:  i,
				URL:    fmt.Sprintf("/media/file?path=%s", url.QueryEscape(img)),
				Format: "image",
				Name:   filepath.Base(img),
			}
		}
		return pages, nil
	case "cbz", "zip":
		entries, err := ListZipImages(path)
		if err != nil {
			return nil, err
		}
		pages := make([]models.Page, len(entries))
		for i, entry := range entries {
			pages[i] = models.Page{
				Index:  i,
				URL:    fmt.Sprintf("/media/zip?path=%s&entry=%s", url.QueryEscape(path), url.QueryEscape(entry)),
				Format: "image",
				Name:   filepath.Base(entry),
			}
		}
		return pages, nil
	case "pdf":
		// PDF is rendered client-side via pdf.js from /media/file streaming endpoint
		return []models.Page{{
			Index:  0,
			URL:    fmt.Sprintf("/media/file?path=%s", url.QueryEscape(path)),
			Format: "pdf",
			Name:   filepath.Base(path),
		}}, nil
	default:
		return nil, fmt.Errorf("unsupported local format: %s", format)
	}
}

// NaturalLess compares strings numerically where digits appear (e.g., "page2.jpg" < "page10.jpg").
func NaturalLess(a, b string) bool {
	la, lb := strings.ToLower(a), strings.ToLower(b)
	ia, ib := 0, 0
	for ia < len(la) && ib < len(lb) {
		ca, cb := rune(la[ia]), rune(lb[ib])
		if unicode.IsDigit(ca) && unicode.IsDigit(cb) {
			ja := ia
			for ja < len(la) && unicode.IsDigit(rune(la[ja])) {
				ja++
			}
			jb := ib
			for jb < len(lb) && unicode.IsDigit(rune(lb[jb])) {
				jb++
			}
			na, _ := strconv.Atoi(la[ia:ja])
			nb, _ := strconv.Atoi(lb[ib:jb])
			if na != nb {
				return na < nb
			}
			if (ja - ia) != (jb - ib) {
				return (ja - ia) < (jb - ib)
			}
			ia, ib = ja, jb
			continue
		}
		if ca != cb {
			return ca < cb
		}
		ia++
		ib++
	}
	return len(la) < len(lb)
}
