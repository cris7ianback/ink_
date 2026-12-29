package main

import (
	"fmt"
	"io"
	"mime"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"time"

	"ink/internal/local"
)

func serveDetectedFile(w http.ResponseWriter, r *http.Request, filePath string) {
	f, err := os.Open(filePath)
	if err != nil {
		http.Error(w, err.Error(), http.StatusNotFound)
		return
	}
	defer f.Close()

	ct := mime.TypeByExtension(strings.ToLower(filepath.Ext(filePath)))
	if ct == "" || strings.HasSuffix(strings.ToLower(filePath), ".img") {
		head := make([]byte, 512)
		n, _ := f.Read(head)
		ct = http.DetectContentType(head[:n])
		_, _ = f.Seek(0, io.SeekStart)
	}
	if ct != "" {
		w.Header().Set("Content-Type", ct)
	}
	w.Header().Set("Cache-Control", "public, max-age=86400")
	info, err := f.Stat()
	if err != nil {
		http.Error(w, err.Error(), http.StatusInternalServerError)
		return
	}
	http.ServeContent(w, r, filepath.Base(filePath), info.ModTime(), f)
}

func (a *App) mediaHandler() http.Handler {
	proxyClient := &http.Client{Timeout: 30 * time.Second}

	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		switch r.URL.Path {
		case "/media/file":
			p := r.URL.Query().Get("path")
			if p == "" {
				http.Error(w, "missing path", http.StatusBadRequest)
				return
			}
			serveDetectedFile(w, r, p)

		case "/media/zip":
			zipPath := r.URL.Query().Get("path")
			entry := r.URL.Query().Get("entry")
			if zipPath == "" || entry == "" {
				http.Error(w, "missing zip params", http.StatusBadRequest)
				return
			}
			data, err := local.ReadZipEntry(zipPath, entry)
			if err != nil {
				http.Error(w, err.Error(), http.StatusNotFound)
				return
			}
			ct := mime.TypeByExtension(strings.ToLower(filepath.Ext(entry)))
			if ct == "" {
				ct = http.DetectContentType(data)
			}
			w.Header().Set("Content-Type", ct)
			w.Header().Set("Cache-Control", "public, max-age=86400")
			_, _ = w.Write(data)

		case "/media/gdrive":
			fileID := r.URL.Query().Get("fileId")
			format := r.URL.Query().Get("format")
			if fileID == "" {
				http.Error(w, "missing fileId", http.StatusBadRequest)
				return
			}
			if format == "" {
				format = "image"
			}
			cachedPath, err := a.gdrive.DownloadToCache(r.Context(), fileID, format)
			if err != nil {
				http.Error(w, err.Error(), http.StatusBadGateway)
				return
			}
			serveDetectedFile(w, r, cachedPath)

		case "/media/proxy":
			target := r.URL.Query().Get("url")
			if target == "" || (!strings.HasPrefix(target, "http://") && !strings.HasPrefix(target, "https://")) {
				http.Error(w, "invalid url", http.StatusBadRequest)
				return
			}
			if cachedPath, ok := a.cache.Exists("remote", target, ".img"); ok {
				serveDetectedFile(w, r, cachedPath)
				return
			}
			req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target, nil)
			if err != nil {
				http.Error(w, err.Error(), http.StatusBadRequest)
				return
			}
			req.Header.Set("User-Agent", "InkMangaReader/0.1")
			req.Header.Set("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
			if parsed, err := req.URL.Parse(target); err == nil && parsed.Host != "" {
				req.Header.Set("Referer", parsed.Scheme+"://"+parsed.Host+"/")
			}
			resp, err := proxyClient.Do(req)
			if err != nil {
				http.Error(w, err.Error(), http.StatusBadGateway)
				return
			}
			defer resp.Body.Close()
			if resp.StatusCode < 200 || resp.StatusCode >= 300 {
				http.Error(w, fmt.Sprintf("upstream HTTP %d", resp.StatusCode), http.StatusBadGateway)
				return
			}
			if cachedPath, err := a.cache.WriteStream("remote", target, ".img", resp.Body); err == nil {
				serveDetectedFile(w, r, cachedPath)
				return
			}
			w.Header().Set("Content-Type", resp.Header.Get("Content-Type"))
			_, _ = io.Copy(w, resp.Body)

		default:
			http.NotFound(w, r)
		}
	})
}
