package sources

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"ink/internal/local"
	"ink/internal/models"
)

const anzMangaBase = "https://www.anzmanga25.com"

type AnzMangaSource struct {
	client *http.Client
}

func NewAnzManga() *AnzMangaSource {
	return &AnzMangaSource{
		client: &http.Client{Timeout: 20 * time.Second},
	}
}

func (a *AnzMangaSource) Info() models.SourceInfo {
	return models.SourceInfo{
		ID:          "anzmanga",
		Name:        "AnzManga",
		Type:        "anzmanga",
		Description: "AnzManga (Español) — catálogo y estrenos diarios",
		BaseURL:     anzMangaBase,
	}
}

func (a *AnzMangaSource) fetchText(ctx context.Context, rawURL string) (string, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("User-Agent", "InkMangaReader/0.1")
	req.Header.Set("Referer", anzMangaBase+"/")
	resp, err := a.client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("AnzManga HTTP %d", resp.StatusCode)
	}
	b, err := io.ReadAll(resp.Body)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

var (
	anzHomeMangaRe = regexp.MustCompile(`href="` + regexp.QuoteMeta(anzMangaBase) + `/manga/([a-zA-Z0-9\-_]+)"[^>]*>\s*([^<]{2,90})`)
	anzPageImgRe   = regexp.MustCompile(`class=["'][^"']*img-responsive[^"']*["'][^>]*data-src\s*=\s*['"]\s*(https?://[^'"]+?)\s*['"]`)
)

func (a *AnzMangaSource) Search(ctx context.Context, query string, page int) ([]models.MangaSearchResult, error) {
	q := strings.TrimSpace(query)
	if q == "" {
		// Return recent/popular mangas from homepage
		body, err := a.fetchText(ctx, anzMangaBase)
		if err != nil {
			return nil, err
		}
		matches := anzHomeMangaRe.FindAllStringSubmatch(body, -1)
		seen := map[string]bool{}
		results := []models.MangaSearchResult{}
		for _, m := range matches {
			slug := strings.TrimSpace(m[1])
			title := strings.TrimSpace(m[2])
			if slug == "" || title == "" || seen[slug] {
				continue
			}
			seen[slug] = true
			cover := fmt.Sprintf("%s/uploads/manga/%s/cover/cover_250x350.jpg", anzMangaBase, slug)
			results = append(results, models.MangaSearchResult{
				ID:         slug,
				SourceID:   "anzmanga",
				SourceType: "anzmanga",
				Title:      title,
				CoverURL:   "/media/proxy?url=" + url.QueryEscape(cover),
				Status:     "ES",
			})
			if len(results) >= 30 {
				break
			}
		}
		return results, nil
	}

	body, err := a.fetchText(ctx, fmt.Sprintf("%s/search?query=%s", anzMangaBase, url.QueryEscape(q)))
	if err != nil {
		return nil, err
	}
	var payload struct {
		Suggestions []struct {
			Value string `json:"value"`
			Data  string `json:"data"`
		} `json:"suggestions"`
	}
	if err := json.Unmarshal([]byte(body), &payload); err != nil {
		return nil, err
	}

	results := make([]models.MangaSearchResult, 0, len(payload.Suggestions))
	for _, s := range payload.Suggestions {
		slug := strings.TrimSpace(s.Data)
		if slug == "" {
			continue
		}
		cover := fmt.Sprintf("%s/uploads/manga/%s/cover/cover_250x350.jpg", anzMangaBase, slug)
		results = append(results, models.MangaSearchResult{
			ID:         slug,
			SourceID:   "anzmanga",
			SourceType: "anzmanga",
			Title:      strings.TrimSpace(s.Value),
			CoverURL:   "/media/proxy?url=" + url.QueryEscape(cover),
			Status:     "ES",
		})
	}
	return results, nil
}

func (a *AnzMangaSource) GetChapters(ctx context.Context, mangaID string) ([]models.Chapter, error) {
	mangaURL := fmt.Sprintf("%s/manga/%s", anzMangaBase, url.PathEscape(mangaID))
	body, err := a.fetchText(ctx, mangaURL)
	if err != nil {
		return nil, err
	}

	re := regexp.MustCompile(`href="(https?://[^"]+/manga/` + regexp.QuoteMeta(mangaID) + `/([^"/#?]+))"`)
	matches := re.FindAllStringSubmatch(body, -1)

	seen := map[string]bool{}
	chapters := []models.Chapter{}
	for _, m := range matches {
		chURL := m[1]
		chSlug := strings.TrimSpace(m[2])
		if chSlug == "" || seen[chSlug] {
			continue
		}
		seen[chSlug] = true
		num, _ := strconv.ParseFloat(strings.ReplaceAll(chSlug, "-", "."), 64)
		chapters = append(chapters, models.Chapter{
			ID:         chURL,
			MangaID:    mangaID,
			Title:      "Capítulo " + chSlug,
			Number:     num,
			Language:   "es",
			SourceType: "anzmanga",
			SourceID:   "anzmanga",
			PathOrID:   chURL,
			Format:     "remote",
		})
	}

	sort.Slice(chapters, func(i, j int) bool {
		if chapters[i].Number != chapters[j].Number {
			return chapters[i].Number < chapters[j].Number
		}
		return local.NaturalLess(chapters[i].Title, chapters[j].Title)
	})
	return chapters, nil
}

func (a *AnzMangaSource) GetPages(ctx context.Context, chapterID string) ([]models.Page, error) {
	chURL := chapterID
	if !strings.HasPrefix(chURL, "http") {
		chURL = anzMangaBase + "/" + strings.TrimLeft(chURL, "/")
	}
	body, err := a.fetchText(ctx, chURL)
	if err != nil {
		return nil, err
	}

	matches := anzPageImgRe.FindAllStringSubmatch(body, -1)
	pages := make([]models.Page, 0, len(matches))
	for i, m := range matches {
		imgURL := strings.TrimSpace(m[1])
		if imgURL == "" {
			continue
		}
		pages = append(pages, models.Page{
			Index:  i,
			URL:    "/media/proxy?url=" + url.QueryEscape(imgURL),
			Format: "image",
			Name:   fmt.Sprintf("Página %d", i+1),
		})
	}
	return pages, nil
}
