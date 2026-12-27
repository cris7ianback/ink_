package sources

import (
	"context"
	"encoding/xml"
	"fmt"
	"net/http"
	"net/url"
	"path"
	"strings"
	"time"

	"ink/internal/cache"
	"ink/internal/local"
	"ink/internal/models"
)

type OPDSSource struct {
	feed   models.OPDSFeed
	client *http.Client
	cache  *cache.Manager
}

func NewOPDS(feed models.OPDSFeed, cm *cache.Manager) *OPDSSource {
	return &OPDSSource{
		feed:   feed,
		client: &http.Client{Timeout: 25 * time.Second},
		cache:  cm,
	}
}

func (o *OPDSSource) Info() models.SourceInfo {
	return models.SourceInfo{
		ID:          "opds_" + o.feed.ID,
		Name:        o.feed.Name,
		Type:        "opds",
		Description: "Catálogo OPDS 1.2 (" + o.feed.URL + ")",
		BaseURL:     o.feed.URL,
	}
}

type atomFeed struct {
	XMLName xml.Name    `xml:"feed"`
	Title   string      `xml:"title"`
	Entries []atomEntry `xml:"entry"`
}

type atomEntry struct {
	ID      string     `xml:"id"`
	Title   string     `xml:"title"`
	Summary string     `xml:"summary"`
	Content string     `xml:"content"`
	Author  atomAuthor `xml:"author"`
	Links   []atomLink `xml:"link"`
}

type atomAuthor struct {
	Name string `xml:"name"`
}

type atomLink struct {
	Href string `xml:"href,attr"`
	Rel  string `xml:"rel,attr"`
	Type string `xml:"type,attr"`
}

func (o *OPDSSource) fetchFeed(ctx context.Context, rawURL string) (*atomFeed, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "InkMangaReader/0.1")
	if o.feed.Username != "" {
		req.SetBasicAuth(o.feed.Username, o.feed.Password)
	}
	resp, err := o.client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return nil, fmt.Errorf("OPDS HTTP %d", resp.StatusCode)
	}
	var feed atomFeed
	if err := xml.NewDecoder(resp.Body).Decode(&feed); err != nil {
		return nil, err
	}
	return &feed, nil
}

func resolveRelative(base, href string) string {
	b, err := url.Parse(base)
	if err != nil {
		return href
	}
	h, err := url.Parse(href)
	if err != nil {
		return href
	}
	return b.ResolveReference(h).String()
}

func (o *OPDSSource) Search(ctx context.Context, query string, page int) ([]models.MangaSearchResult, error) {
	feed, err := o.fetchFeed(ctx, o.feed.URL)
	if err != nil {
		return nil, err
	}
	q := strings.ToLower(strings.TrimSpace(query))
	results := []models.MangaSearchResult{}
	for _, e := range feed.Entries {
		if q != "" && !strings.Contains(strings.ToLower(e.Title), q) && !strings.Contains(strings.ToLower(e.Summary), q) {
			continue
		}
		var targetHref, coverURL string
		for _, l := range e.Links {
			abs := resolveRelative(o.feed.URL, l.Href)
			if strings.Contains(l.Rel, "image") || strings.Contains(l.Rel, "thumbnail") {
				if coverURL == "" {
					coverURL = "/media/proxy?url=" + url.QueryEscape(abs)
				}
			}
			if strings.Contains(l.Rel, "acquisition") || strings.Contains(l.Type, "atom+xml") {
				if targetHref == "" {
					targetHref = abs
				}
			}
		}
		if targetHref == "" {
			targetHref = o.feed.URL
		}
		desc := e.Summary
		if desc == "" {
			desc = e.Content
		}
		results = append(results, models.MangaSearchResult{
			ID:          targetHref,
			SourceID:    o.Info().ID,
			SourceType:  "opds",
			Title:       e.Title,
			Description: desc,
			CoverURL:    coverURL,
			Author:      e.Author.Name,
		})
	}
	return results, nil
}

func (o *OPDSSource) GetChapters(ctx context.Context, mangaID string) ([]models.Chapter, error) {
	// If mangaID is already a direct acquisition link (cbz/zip/pdf), return it as a single chapter.
	lower := strings.ToLower(mangaID)
	if strings.HasSuffix(lower, ".cbz") || strings.HasSuffix(lower, ".zip") || strings.HasSuffix(lower, ".pdf") {
		format := strings.TrimPrefix(path.Ext(lower), ".")
		_, cached := o.cache.Exists("opds", mangaID, "."+format)
		return []models.Chapter{{
			ID:         mangaID,
			MangaID:    mangaID,
			Title:      path.Base(mangaID),
			Number:     1,
			SourceType: "opds",
			SourceID:   o.Info().ID,
			PathOrID:   mangaID,
			Format:     format,
			IsOffline:  cached,
		}}, nil
	}

	feed, err := o.fetchFeed(ctx, mangaID)
	if err != nil {
		return nil, err
	}
	chapters := []models.Chapter{}
	for i, e := range feed.Entries {
		for _, l := range e.Links {
			if strings.Contains(l.Rel, "acquisition") {
				abs := resolveRelative(mangaID, l.Href)
				format := "cbz"
				if strings.Contains(strings.ToLower(l.Type), "pdf") || strings.HasSuffix(strings.ToLower(abs), ".pdf") {
					format = "pdf"
				} else if strings.HasSuffix(strings.ToLower(abs), ".zip") {
					format = "zip"
				}
				_, cached := o.cache.Exists("opds", abs, "."+format)
				chapters = append(chapters, models.Chapter{
					ID:         abs,
					MangaID:    mangaID,
					Title:      e.Title,
					Number:     float64(i + 1),
					SourceType: "opds",
					SourceID:   o.Info().ID,
					PathOrID:   abs,
					Format:     format,
					IsOffline:  cached,
				})
				break
			}
		}
	}
	return chapters, nil
}

func (o *OPDSSource) GetPages(ctx context.Context, chapterID string) ([]models.Page, error) {
	ext := ".cbz"
	format := "cbz"
	lower := strings.ToLower(chapterID)
	if strings.HasSuffix(lower, ".pdf") {
		ext = ".pdf"
		format = "pdf"
	} else if strings.HasSuffix(lower, ".zip") {
		ext = ".zip"
		format = "zip"
	}

	cachedPath, ok := o.cache.Exists("opds", chapterID, ext)
	if !ok {
		req, err := http.NewRequestWithContext(ctx, http.MethodGet, chapterID, nil)
		if err != nil {
			return nil, err
		}
		req.Header.Set("User-Agent", "InkMangaReader/0.1")
		if o.feed.Username != "" {
			req.SetBasicAuth(o.feed.Username, o.feed.Password)
		}
		resp, err := o.client.Do(req)
		if err != nil {
			return nil, err
		}
		defer resp.Body.Close()
		if resp.StatusCode < 200 || resp.StatusCode >= 300 {
			return nil, fmt.Errorf("OPDS download HTTP %d", resp.StatusCode)
		}
		cachedPath, err = o.cache.WriteStream("opds", chapterID, ext, resp.Body)
		if err != nil {
			return nil, err
		}
	}

	return local.GetLocalPages(cachedPath, format)
}
