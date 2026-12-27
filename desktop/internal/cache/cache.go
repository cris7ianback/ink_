package cache

import (
	"crypto/sha256"
	"encoding/hex"
	"io"
	"os"
	"path/filepath"

	"ink/internal/models"
)

type Manager struct {
	root string
}

func New(dataDir string) (*Manager, error) {
	root := filepath.Join(dataDir, "cache")
	if err := os.MkdirAll(root, 0o755); err != nil {
		return nil, err
	}
	return &Manager{root: root}, nil
}

func (m *Manager) Root() string {
	return m.root
}

func (m *Manager) PathForKey(namespace, key, ext string) string {
	sum := sha256.Sum256([]byte(key))
	name := hex.EncodeToString(sum[:16])
	if ext != "" && ext[0] != '.' {
		ext = "." + ext
	}
	dir := filepath.Join(m.root, namespace)
	_ = os.MkdirAll(dir, 0o755)
	return filepath.Join(dir, name+ext)
}

func (m *Manager) Exists(namespace, key, ext string) (string, bool) {
	p := m.PathForKey(namespace, key, ext)
	info, err := os.Stat(p)
	if err != nil || info.IsDir() || info.Size() == 0 {
		return p, false
	}
	return p, true
}

func (m *Manager) WriteStream(namespace, key, ext string, r io.Reader) (string, error) {
	p := m.PathForKey(namespace, key, ext)
	tmp := p + ".tmp"
	f, err := os.Create(tmp)
	if err != nil {
		return "", err
	}
	if _, err := io.Copy(f, r); err != nil {
		_ = f.Close()
		_ = os.Remove(tmp)
		return "", err
	}
	if err := f.Close(); err != nil {
		_ = os.Remove(tmp)
		return "", err
	}
	if err := os.Rename(tmp, p); err != nil {
		_ = os.Remove(tmp)
		return "", err
	}
	return p, nil
}

func (m *Manager) Stats() (models.CacheStats, error) {
	stats := models.CacheStats{CacheDir: m.root}
	err := filepath.Walk(m.root, func(path string, info os.FileInfo, err error) error {
		if err != nil {
			return nil
		}
		if !info.IsDir() {
			stats.TotalFiles++
			stats.TotalBytes += info.Size()
		}
		return nil
	})
	return stats, err
}

func (m *Manager) Clear() error {
	entries, err := os.ReadDir(m.root)
	if err != nil {
		return err
	}
	for _, e := range entries {
		_ = os.RemoveAll(filepath.Join(m.root, e.Name()))
	}
	return nil
}
