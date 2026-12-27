package sources

import (
	"context"
	"fmt"
	"sync"

	"ink/internal/models"
)

// MangaSource is the modular interface that any external source implements.
// Adding a new site/connector only requires implementing this interface and registering it.
type MangaSource interface {
	Info() models.SourceInfo
	Search(ctx context.Context, query string, page int) ([]models.MangaSearchResult, error)
	GetChapters(ctx context.Context, mangaID string) ([]models.Chapter, error)
	GetPages(ctx context.Context, chapterID string) ([]models.Page, error)
}

type Registry struct {
	mu      sync.RWMutex
	sources map[string]MangaSource
	order   []string
}

func NewRegistry() *Registry {
	return &Registry{
		sources: make(map[string]MangaSource),
		order:   []string{},
	}
}

func (r *Registry) Register(src MangaSource) {
	r.mu.Lock()
	defer r.mu.Unlock()
	id := src.Info().ID
	if _, exists := r.sources[id]; !exists {
		r.order = append(r.order, id)
	}
	r.sources[id] = src
}

func (r *Registry) Unregister(id string) {
	r.mu.Lock()
	defer r.mu.Unlock()
	delete(r.sources, id)
	filtered := make([]string, 0, len(r.order))
	for _, k := range r.order {
		if k != id {
			filtered = append(filtered, k)
		}
	}
	r.order = filtered
}

func (r *Registry) Get(id string) (MangaSource, error) {
	r.mu.RLock()
	defer r.mu.RUnlock()
	src, ok := r.sources[id]
	if !ok {
		return nil, fmt.Errorf("source not found: %s", id)
	}
	return src, nil
}

func (r *Registry) List() []models.SourceInfo {
	r.mu.RLock()
	defer r.mu.RUnlock()
	out := make([]models.SourceInfo, 0, len(r.order))
	for _, id := range r.order {
		if src, ok := r.sources[id]; ok {
			out = append(out, src.Info())
		}
	}
	return out
}
