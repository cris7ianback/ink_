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

// CustomWebSource is a universal web manga connector added by the user via URL.
// It auto-detects MyMangaReaderCMS (e.g. anzmangashd.com, anzmanga25.com) and
// WordPress Madara sites (/?s=...&post_type=wp-manga), with a generic HTML fallback.
type CustomWebSource struct {
	cfg     models.CustomSource
	baseURL string
	client  *http.Client
}

func NewCustomWeb(cfg models.CustomSource) *CustomWebSource {
	u := strings.TrimRight(strings.TrimSpace(cfg.BaseURL), "/")
	if u != "" && !strings.HasPrefix(u, "http://") && !strings.HasPrefix(u, "https://") {
		u = "https://" + u
	}
	return &CustomWebSource{
		cfg:     cfg,
		baseURL: u,
		client:  &http.Client{Timeout: 20 * time.Second},
	}
}

func (c *CustomWebSource) Info() models.SourceInfo {
	return models.SourceInfo{
		ID:          "web_" + c.cfg.ID,
		Name:        c.cfg.Name,
		Type:        "web",
		Description: "Fuente web personalizada (" + c.baseURL + ")",
		BaseURL:     c.baseURL,
	}
}

func (c *CustomWebSource) fetchText(ctx context.Context, rawURL string) (string, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("User-Agent", "InkMangaReader/0.1")
	req.Header.Set("Referer", c.baseURL+"/")
	resp, err := c.client.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("%s HTTP %d", c.cfg.Name, resp.StatusCode)
	}
	b, err := io.ReadAll(resp.Body)
	if err != nil {
		return "", err
	}
	return string(b), nil
}

var (
	customImgDataSrcRe = regexp.MustCompile(`<img[^>]+(?:data-src|data-lazy-src|data-original)\s*=\s*['"]\s*(https?://[^'"]+?)\s*['"]`)
	customImgSrcRe     = regexp.MustCompile(`<img[^>]+class=['"][^'"]*(?:wp-manga-chapter-img|img-responsive|reading-content)[^'"]*['"][^>]+src\s*=\s*['"]\s*(https?://[^'"]+?)\s*['"]`)
	madaraLinkRe       = regexp.MustCompile(`href="(https?://[^"]+/manga/([a-zA-Z0-9\-_]+)/?)"[^>]*>\s*([^<]{2,90})`)
)

func (c *CustomWebSource) Search(ctx context.Context, query string, page int) ([]models.MangaSearchResult, error) {
	q := strings.TrimSpace(query)
	// 1. Try MyMangaReaderCMS JSON search endpoint (/search?query=...)
	if q != "" {
		if body, err := c.fetchText(ctx, fmt.Sprintf("%s/search?query=%s", c.baseURL, url.QueryEscape(q))); err == nil {
			var payload struct {
				Suggestions []struct {
					Value string `json:"value"`
					Data  string `json:"data"`
				} `json:"suggestions"`
			}
			if json.Unmarshal([]byte(body), &payload) == nil && len(payload.Suggestions) > 0 {
				results := make([]models.MangaSearchResult, 0, len(payload.Suggestions))
				for _, s := range payload.Suggestions {
					slug := strings.TrimSpace(s.Data)
					if slug == "" {
						continue
					}
					cover := fmt.Sprintf("%s/uploads/manga/%s/cover/cover_250x350.jpg", c.baseURL, slug)
					results = append(results, models.MangaSearchResult{
						ID:         fmt.Sprintf("%s/manga/%s", c.baseURL, slug),
						SourceID:   c.Info().ID,
						SourceType: "web",
						Title:      strings.TrimSpace(s.Value),
						CoverURL:   "/media/proxy?url=" + url.QueryEscape(cover),
						Status:     c.cfg.Name,
					})
				}
				return results, nil
			}
		}
	}

	// 2. Try homepage (when query is empty) or Madara WP search (/?s=...&post_type=wp-manga)
	targetURL := c.baseURL
	if q != "" {
		targetURL = fmt.Sprintf("%s/?s=%s&post_type=wp-manga", c.baseURL, url.QueryEscape(q))
	}
	body, err := c.fetchText(ctx, targetURL)
	if err != nil {
		return nil, err
	}
	matches := madaraLinkRe.FindAllStringSubmatch(body, -1)
	seen := map[string]bool{}
	results := []models.MangaSearchResult{}
	for _, m := range matches {
		mangaURL := strings.TrimRight(m[1], "/")
		slug := strings.TrimSpace(m[2])
		title := strings.TrimSpace(m[3])
		if slug == "" || title == "" || seen[slug] {
			continue
		}
		seen[slug] = true
		cover := fmt.Sprintf("%s/uploads/manga/%s/cover/cover_250x350.jpg", c.baseURL, slug)
		results = append(results, models.MangaSearchResult{
			ID:         mangaURL,
			SourceID:   c.Info().ID,
			SourceType: "web",
			Title:      title,
			CoverURL:   "/media/proxy?url=" + url.QueryEscape(cover),
			Status:     c.cfg.Name,
		})
		if len(results) >= 30 {
			break
		}
	}
	return results, nil
}

func (c *CustomWebSource) GetChapters(ctx context.Context, mangaID string) ([]models.Chapter, error) {
	mangaURL := mangaID
	if !strings.HasPrefix(mangaURL, "http") {
		mangaURL = fmt.Sprintf("%s/manga/%s", c.baseURL, strings.TrimLeft(mangaID, "/"))
	}
	body, err := c.fetchText(ctx, mangaURL)
	if err != nil {
		return nil, err
	}

	cleanMangaURL := strings.TrimRight(mangaURL, "/")
	re := regexp.MustCompile(`href="(` + regexp.QuoteMeta(cleanMangaURL) + `/([^"/#?]+)/?)"`)
	matches := re.FindAllStringSubmatch(body, -1)

	seen := map[string]bool{}
	chapters := []models.Chapter{}
	for _, m := range matches {
		chURL := strings.TrimRight(m[1], "/")
		chSlug := strings.TrimSpace(m[2])
		if chSlug == "" || seen[chSlug] || chSlug == "feed" {
			continue
		}
		seen[chSlug] = true
		numStr := regexp.MustCompile(`[0-9]+(?:\.[0-9]+)?`).FindString(strings.ReplaceAll(chSlug, "-", "."))
		num, _ := strconv.ParseFloat(numStr, 64)
		title := "Capítulo " + chSlug
		if strings.HasPrefix(strings.ToLower(chSlug), "capitulo") || strings.HasPrefix(strings.ToLower(chSlug), "chapter") {
			title = strings.ReplaceAll(chSlug, "-", " ")
		}
		chapters = append(chapters, models.Chapter{
			ID:         chURL,
			MangaID:    mangaID,
			Title:      title,
			Number:     num,
			SourceType: "web",
			SourceID:   c.Info().ID,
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

func (c *CustomWebSource) GetPages(ctx context.Context, chapterID string) ([]models.Page, error) {
	chURL := chapterID
	if !strings.HasPrefix(chURL, "http") {
		chURL = c.baseURL + "/" + strings.TrimLeft(chURL, "/")
	}
	body, err := c.fetchText(ctx, chURL)
	if err != nil {
		return nil, err
	}

	urls := []string{}
	seen := map[string]bool{}
	addURL := func(raw string) {
		u := strings.TrimSpace(raw)
		if u == "" || seen[u] || strings.Contains(strings.ToLower(u), "logo") || strings.Contains(strings.ToLower(u), "avatar") {
			return
		}
		seen[u] = true
		urls = append(urls, u)
	}

	for _, m := range customImgDataSrcRe.FindAllStringSubmatch(body, -1) {
		addURL(m[1])
	}
	if len(urls) == 0 {
		for _, m := range customImgSrcRe.FindAllStringSubmatch(body, -1) {
			addURL(m[1])
		}
	}

	pages := make([]models.Page, len(urls))
	for i, imgURL := range urls {
		pages[i] = models.Page{
			Index:  i,
			URL:    "/media/proxy?url=" + url.QueryEscape(imgURL),
			Format: "image",
			Name:   fmt.Sprintf("Página %d", i+1),
		}
	}
	return pages, nil
}
