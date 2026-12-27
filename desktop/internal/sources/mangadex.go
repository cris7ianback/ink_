package sources

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"ink/internal/models"
)

const mangaDexBase = "https://api.mangadex.org"

type MangaDexSource struct {
	client    *http.Client
	languages []string
}

func NewMangaDex(languages []string) *MangaDexSource {
	if len(languages) == 0 {
		languages = []string{"es", "es-la", "en"}
	}
	return &MangaDexSource{
		client:    &http.Client{Timeout: 20 * time.Second},
		languages: languages,
	}
}

func (m *MangaDexSource) SetLanguages(langs []string) {
	if len(langs) > 0 {
		m.languages = langs
	}
}

func (m *MangaDexSource) Info() models.SourceInfo {
	return models.SourceInfo{
		ID:          "mangadex",
		Name:        "MangaDex",
		Type:        "mangadex",
		Description: "API oficial v5 de MangaDex (multilenguaje)",
		BaseURL:     "https://mangadex.org",
	}
}

func (m *MangaDexSource) doJSON(ctx context.Context, rawURL string, target any) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, rawURL, nil)
	if err != nil {
		return err
	}
	req.Header.Set("User-Agent", "InkMangaReader/0.1")
	req.Header.Set("Accept", "application/json")

	resp, err := m.client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("mangadex HTTP %d", resp.StatusCode)
	}
	return json.NewDecoder(resp.Body).Decode(target)
}

func pickLocalized(m map[string]string, langs []string) string {
	for _, l := range langs {
		if v, ok := m[l]; ok && strings.TrimSpace(v) != "" {
			return v
		}
	}
	for _, l := range []string{"en", "es", "es-la", "ja-ro", "ja"} {
		if v, ok := m[l]; ok && strings.TrimSpace(v) != "" {
			return v
		}
	}
	for _, v := range m {
		if strings.TrimSpace(v) != "" {
			return v
		}
	}
	return ""
}

func (m *MangaDexSource) Search(ctx context.Context, query string, page int) ([]models.MangaSearchResult, error) {
	if page < 1 {
		page = 1
	}
	limit := 24
	offset := (page - 1) * limit

	params := url.Values{}
	params.Set("limit", strconv.Itoa(limit))
	params.Set("offset", strconv.Itoa(offset))
	params.Add("includes[]", "cover_art")
	params.Add("includes[]", "author")
	params.Add("contentRating[]", "safe")
	params.Add("contentRating[]", "suggestive")
	if strings.TrimSpace(query) != "" {
		params.Set("title", query)
		params.Set("order[relevance]", "desc")
	} else {
		params.Set("order[followedCount]", "desc")
	}

	var payload struct {
		Data []struct {
			ID         string `json:"id"`
			Attributes struct {
				Title       map[string]string `json:"title"`
				Description map[string]string `json:"description"`
				Status      string            `json:"status"`
				Tags        []struct {
					Attributes struct {
						Name map[string]string `json:"name"`
					} `json:"attributes"`
				} `json:"tags"`
			} `json:"attributes"`
			Relationships []struct {
				Type       string `json:"type"`
				Attributes struct {
					FileName string `json:"fileName"`
					Name     string `json:"name"`
				} `json:"attributes"`
			} `json:"relationships"`
		} `json:"data"`
	}

	if err := m.doJSON(ctx, mangaDexBase+"/manga?"+params.Encode(), &payload); err != nil {
		return nil, err
	}

	results := make([]models.MangaSearchResult, 0, len(payload.Data))
	for _, d := range payload.Data {
		title := pickLocalized(d.Attributes.Title, m.languages)
		desc := pickLocalized(d.Attributes.Description, m.languages)
		var coverURL, author string
		for _, rel := range d.Relationships {
			if rel.Type == "cover_art" && rel.Attributes.FileName != "" {
				rawCover := fmt.Sprintf("https://uploads.mangadex.org/covers/%s/%s.256.jpg", d.ID, rel.Attributes.FileName)
				coverURL = "/media/proxy?url=" + url.QueryEscape(rawCover)
			}
			if rel.Type == "author" && rel.Attributes.Name != "" && author == "" {
				author = rel.Attributes.Name
			}
		}
		tags := []string{}
		for _, t := range d.Attributes.Tags {
			if n := pickLocalized(t.Attributes.Name, []string{"en"}); n != "" {
				tags = append(tags, n)
			}
			if len(tags) >= 4 {
				break
			}
		}
		results = append(results, models.MangaSearchResult{
			ID:          d.ID,
			SourceID:    "mangadex",
			SourceType:  "mangadex",
			Title:       title,
			Description: desc,
			CoverURL:    coverURL,
			Author:      author,
			Status:      d.Attributes.Status,
			Tags:        tags,
		})
	}
	return results, nil
}

func (m *MangaDexSource) GetChapters(ctx context.Context, mangaID string) ([]models.Chapter, error) {
	params := url.Values{}
	params.Set("limit", "100")
	params.Set("order[chapter]", "asc")
	for _, lang := range m.languages {
		params.Add("translatedLanguage[]", lang)
	}
	params.Add("contentRating[]", "safe")
	params.Add("contentRating[]", "suggestive")
	params.Add("contentRating[]", "erotica")

	var payload struct {
		Data []struct {
			ID         string `json:"id"`
			Attributes struct {
				Volume             string `json:"volume"`
				Chapter            string `json:"chapter"`
				Title              string `json:"title"`
				TranslatedLanguage string `json:"translatedLanguage"`
				Pages              int    `json:"pages"`
				ExternalURL        string `json:"externalUrl"`
			} `json:"attributes"`
		} `json:"data"`
	}

	if err := m.doJSON(ctx, fmt.Sprintf("%s/manga/%s/feed?%s", mangaDexBase, url.PathEscape(mangaID), params.Encode()), &payload); err != nil {
		return nil, err
	}

	chapters := make([]models.Chapter, 0, len(payload.Data))
	for _, d := range payload.Data {
		if d.Attributes.ExternalURL != "" || d.Attributes.Pages == 0 {
			continue
		}
		num, _ := strconv.ParseFloat(d.Attributes.Chapter, 64)
		title := d.Attributes.Title
		if title == "" {
			if d.Attributes.Chapter != "" {
				title = "Capítulo " + d.Attributes.Chapter
			} else {
				title = "One-shot"
			}
		} else if d.Attributes.Chapter != "" {
			title = fmt.Sprintf("Cap. %s — %s", d.Attributes.Chapter, title)
		}
		chapters = append(chapters, models.Chapter{
			ID:         d.ID,
			MangaID:    mangaID,
			Title:      title,
			Number:     num,
			Volume:     d.Attributes.Volume,
			Language:   d.Attributes.TranslatedLanguage,
			SourceType: "mangadex",
			SourceID:   "mangadex",
			PathOrID:   d.ID,
			Format:     "remote",
			PageCount:  d.Attributes.Pages,
		})
	}
	return chapters, nil
}

func (m *MangaDexSource) GetPages(ctx context.Context, chapterID string) ([]models.Page, error) {
	var payload struct {
		BaseURL string `json:"baseUrl"`
		Chapter struct {
			Hash string   `json:"hash"`
			Data []string `json:"data"`
		} `json:"chapter"`
	}
	if err := m.doJSON(ctx, fmt.Sprintf("%s/at-home/server/%s", mangaDexBase, url.PathEscape(chapterID)), &payload); err != nil {
		return nil, err
	}
	pages := make([]models.Page, len(payload.Chapter.Data))
	for i, file := range payload.Chapter.Data {
		raw := fmt.Sprintf("%s/data/%s/%s", payload.BaseURL, payload.Chapter.Hash, file)
		pages[i] = models.Page{
			Index:  i,
			URL:    "/media/proxy?url=" + url.QueryEscape(raw),
			Format: "image",
			Name:   file,
		}
	}
	return pages, nil
}
