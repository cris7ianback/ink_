package gdrive

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
	"time"

	"ink/internal/cache"
	"ink/internal/db"
	"ink/internal/local"
	"ink/internal/models"
)

const (
	authEndpoint  = "https://accounts.google.com/o/oauth2/v2/auth"
	tokenEndpoint = "https://oauth2.googleapis.com/token"
	driveAPIBase    = "https://www.googleapis.com/drive/v3"
	driveUploadBase = "https://www.googleapis.com/upload/drive/v3"
	driveScope      = "https://www.googleapis.com/auth/drive.readonly https://www.googleapis.com/auth/drive.file"
	syncFileName    = "ink-sync.json"
)

// DefaultClientID and DefaultClientSecret can be injected at build time via -ldflags
// so personal builds connect to Google Drive in a single click with zero setup.
var (
	DefaultClientID     = "276262269814-vegk01gt2kj7njrhci76rbgpi7gh8595.apps.googleusercontent.com"
	DefaultClientSecret = ""
)

// LoadLocalCredentials tries to read credentials.json next to the executable or working directory.
func LoadLocalCredentials() (clientID, clientSecret string) {
	candidates := []string{"credentials.json"}
	if exe, err := os.Executable(); err == nil {
		candidates = append(candidates, filepath.Join(filepath.Dir(exe), "credentials.json"))
	}
	for _, p := range candidates {
		if data, err := os.ReadFile(p); err == nil {
			if id, sec, err := ParseCredentialsJSON(data); err == nil && id != "" {
				return id, sec
			}
		}
	}
	return DefaultClientID, DefaultClientSecret
}

func ParseCredentialsJSON(data []byte) (clientID, clientSecret string, err error) {
	var wrapper struct {
		Installed *struct {
			ClientID     string `json:"client_id"`
			ClientSecret string `json:"client_secret"`
		} `json:"installed"`
		Web *struct {
			ClientID     string `json:"client_id"`
			ClientSecret string `json:"client_secret"`
		} `json:"web"`
		ClientID     string `json:"client_id"`
		ClientSecret string `json:"client_secret"`
	}
	if err := json.Unmarshal(data, &wrapper); err != nil {
		return "", "", fmt.Errorf("JSON inválido: %w", err)
	}
	switch {
	case wrapper.Installed != nil && wrapper.Installed.ClientID != "":
		return wrapper.Installed.ClientID, wrapper.Installed.ClientSecret, nil
	case wrapper.Web != nil && wrapper.Web.ClientID != "":
		return wrapper.Web.ClientID, wrapper.Web.ClientSecret, nil
	case wrapper.ClientID != "":
		return wrapper.ClientID, wrapper.ClientSecret, nil
	default:
		return "", "", fmt.Errorf("el archivo JSON no contiene un client_id válido de Google OAuth")
	}
}

type Token struct {
	AccessToken  string `json:"access_token"`
	RefreshToken string `json:"refresh_token"`
	TokenType    string `json:"token_type"`
	ExpiresAt    int64  `json:"expires_at"`
}

type Client struct {
	store      *db.Store
	cache      *cache.Manager
	httpClient *http.Client
	mu         sync.Mutex
	token      *Token
}

func NewClient(store *db.Store, cm *cache.Manager) *Client {
	c := &Client{
		store:      store,
		cache:      cm,
		httpClient: &http.Client{Timeout: 30 * time.Second},
	}
	_ = c.loadToken()
	return c
}

func (c *Client) loadToken() error {
	raw, err := c.store.GetKV("gdrive_token")
	if err != nil || raw == "" {
		return err
	}
	var tok Token
	if err := json.Unmarshal([]byte(raw), &tok); err != nil {
		return err
	}
	c.token = &tok
	return nil
}

func (c *Client) saveToken(tok *Token) error {
	c.token = tok
	raw, err := json.Marshal(tok)
	if err != nil {
		return err
	}
	return c.store.SetKV("gdrive_token", string(raw))
}

func (c *Client) IsConnected() bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.token != nil && (c.token.AccessToken != "" || c.token.RefreshToken != "")
}

func (c *Client) Disconnect() error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.token = nil
	return c.store.DeleteKV("gdrive_token")
}

func generatePKCE() (verifier, challenge string, err error) {
	buf := make([]byte, 32)
	if _, err = rand.Read(buf); err != nil {
		return "", "", err
	}
	verifier = base64.RawURLEncoding.EncodeToString(buf)
	sum := sha256.Sum256([]byte(verifier))
	challenge = base64.RawURLEncoding.EncodeToString(sum[:])
	return verifier, challenge, nil
}

// Authorize runs an OAuth 2.0 PKCE loopback flow and calls openBrowser(authURL).
func (c *Client) Authorize(ctx context.Context, clientID, clientSecret string, openBrowser func(string)) error {
	if strings.TrimSpace(clientID) == "" {
		return fmt.Errorf("configura tu Google OAuth Client ID en Ajustes primero")
	}

	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return err
	}
	defer ln.Close()

	port := ln.Addr().(*net.TCPAddr).Port
	redirectURI := fmt.Sprintf("http://127.0.0.1:%d/callback", port)

	verifier, challenge, err := generatePKCE()
	if err != nil {
		return err
	}

	codeCh := make(chan string, 1)
	errCh := make(chan error, 1)

	srv := &http.Server{
		Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Path != "/callback" {
				http.NotFound(w, r)
				return
			}
			if e := r.URL.Query().Get("error"); e != "" {
				errCh <- fmt.Errorf("oauth error: %s", e)
				_, _ = w.Write([]byte("<html><body style='background:#0a0a0a;color:#fff;font-family:sans-serif;display:flex;justify-content:center;align-items:center;height:100vh'><h2>Error de autenticación. Puedes cerrar esta pestaña.</h2></body></html>"))
				return
			}
			code := r.URL.Query().Get("code")
			codeCh <- code
			_, _ = w.Write([]byte("<html><body style='background:#0a0a0a;color:#fff;font-family:sans-serif;display:flex;justify-content:center;align-items:center;height:100vh'><h2>Ink conectado a Google Drive. Puedes volver a la app.</h2></body></html>"))
		}),
	}
	go func() {
		_ = srv.Serve(ln)
	}()
	defer srv.Shutdown(context.Background())

	params := url.Values{}
	params.Set("client_id", clientID)
	params.Set("redirect_uri", redirectURI)
	params.Set("response_type", "code")
	params.Set("scope", driveScope)
	params.Set("code_challenge", challenge)
	params.Set("code_challenge_method", "S256")
	params.Set("access_type", "offline")
	params.Set("prompt", "consent")

	openBrowser(authEndpoint + "?" + params.Encode())

	var code string
	select {
	case code = <-codeCh:
	case err := <-errCh:
		return err
	case <-time.After(3 * time.Minute):
		return fmt.Errorf("tiempo de espera agotado para Google Drive")
	case <-ctx.Done():
		return ctx.Err()
	}

	form := url.Values{}
	form.Set("client_id", clientID)
	if clientSecret != "" {
		form.Set("client_secret", clientSecret)
	}
	form.Set("code", code)
	form.Set("code_verifier", verifier)
	form.Set("grant_type", "authorization_code")
	form.Set("redirect_uri", redirectURI)

	return c.exchangeToken(ctx, form)
}

func (c *Client) exchangeToken(ctx context.Context, form url.Values) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, tokenEndpoint, strings.NewReader(form.Encode()))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	resp, err := c.httpClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()

	body, _ := io.ReadAll(resp.Body)
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("token exchange HTTP %d: %s", resp.StatusCode, string(body))
	}

	var parsed struct {
		AccessToken  string `json:"access_token"`
		RefreshToken string `json:"refresh_token"`
		TokenType    string `json:"token_type"`
		ExpiresIn    int64  `json:"expires_in"`
	}
	if err := json.Unmarshal(body, &parsed); err != nil {
		return err
	}

	c.mu.Lock()
	defer c.mu.Unlock()
	refresh := parsed.RefreshToken
	if refresh == "" && c.token != nil {
		refresh = c.token.RefreshToken
	}
	return c.saveToken(&Token{
		AccessToken:  parsed.AccessToken,
		RefreshToken: refresh,
		TokenType:    parsed.TokenType,
		ExpiresAt:    time.Now().Unix() + parsed.ExpiresIn - 60,
	})
}

func (c *Client) ensureAccessToken(ctx context.Context) (string, error) {
	c.mu.Lock()
	tok := c.token
	c.mu.Unlock()

	if tok == nil {
		return "", fmt.Errorf("Google Drive no está conectado")
	}
	if tok.AccessToken != "" && time.Now().Unix() < tok.ExpiresAt {
		return tok.AccessToken, nil
	}
	if tok.RefreshToken == "" {
		return "", fmt.Errorf("sesión de Google Drive expirada, vuelve a conectar")
	}
	settings, err := c.store.GetSettings()
	if err != nil {
		return "", err
	}
	clientID := strings.TrimSpace(settings.GDriveClientID)
	clientSecret := strings.TrimSpace(settings.GDriveClientSecret)
	defID, defSec := LoadLocalCredentials()
	if clientID == "" {
		clientID = defID
	}
	if clientSecret == "" {
		clientSecret = defSec
	}
	form := url.Values{}
	form.Set("client_id", clientID)
	if clientSecret != "" {
		form.Set("client_secret", clientSecret)
	}
	form.Set("refresh_token", tok.RefreshToken)
	form.Set("grant_type", "refresh_token")

	if err := c.exchangeToken(ctx, form); err != nil {
		return "", err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.token.AccessToken, nil
}

func classifyDriveEntry(name, mime string) (isFolder bool, format string) {
	if mime == "application/vnd.google-apps.folder" {
		return true, "folder"
	}
	ext := strings.ToLower(filepath.Ext(name))
	switch ext {
	case ".cbz":
		return false, "cbz"
	case ".zip":
		return false, "zip"
	case ".pdf":
		return false, "pdf"
	default:
		if local.IsImageExt(name) || strings.HasPrefix(mime, "image/") {
			return false, "image"
		}
		if mime == "application/pdf" {
			return false, "pdf"
		}
		if mime == "application/zip" || mime == "application/x-zip-compressed" || mime == "application/x-cbz" || mime == "application/vnd.comicbook+zip" {
			return false, "cbz"
		}
		return false, "other"
	}
}

func (c *Client) ListFolder(ctx context.Context, folderID string) ([]models.DriveEntry, error) {
	token, err := c.ensureAccessToken(ctx)
	if err != nil {
		return nil, err
	}
	if folderID == "" {
		folderID = "root"
	}

	params := url.Values{}
	params.Set("q", fmt.Sprintf("'%s' in parents and trashed = false", folderID))
	params.Set("fields", "files(id,name,mimeType,size,modifiedTime,thumbnailLink,shortcutDetails)")
	params.Set("pageSize", "500")
	params.Set("orderBy", "folder,name")
	params.Set("supportsAllDrives", "true")
	params.Set("includeItemsFromAllDrives", "true")

	req, err := http.NewRequestWithContext(ctx, http.MethodGet, driveAPIBase+"/files?"+params.Encode(), nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Authorization", "Bearer "+token)

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		body, _ := io.ReadAll(resp.Body)
		return nil, fmt.Errorf("Google Drive API HTTP %d: %s", resp.StatusCode, string(body))
	}

	var payload struct {
		Files []struct {
			ID              string `json:"id"`
			Name            string `json:"name"`
			MimeType        string `json:"mimeType"`
			Size            string `json:"size"`
			ModifiedTime    string `json:"modifiedTime"`
			ThumbnailLink   string `json:"thumbnailLink"`
			ShortcutDetails *struct {
				TargetID       string `json:"targetId"`
				TargetMimeType string `json:"targetMimeType"`
			} `json:"shortcutDetails"`
		} `json:"files"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&payload); err != nil {
		return nil, err
	}

	entries := make([]models.DriveEntry, 0, len(payload.Files))
	for _, f := range payload.Files {
		id := f.ID
		mime := f.MimeType
		if mime == "application/vnd.google-apps.shortcut" && f.ShortcutDetails != nil {
			id = f.ShortcutDetails.TargetID
			mime = f.ShortcutDetails.TargetMimeType
		}
		isFolder, format := classifyDriveEntry(f.Name, mime)
		if !isFolder && format == "other" {
			continue
		}
		size, _ := strconv.ParseInt(f.Size, 10, 64)
		_, isCached := c.cache.Exists("gdrive", id, "."+format)
		entries = append(entries, models.DriveEntry{
			ID:           id,
			Name:         f.Name,
			MimeType:     mime,
			IsFolder:     isFolder,
			Size:         size,
			ModifiedTime: f.ModifiedTime,
			Format:       format,
			IsCached:     isCached,
			ThumbnailURL: f.ThumbnailLink,
		})
	}
	sort.Slice(entries, func(i, j int) bool {
		if entries[i].IsFolder != entries[j].IsFolder {
			return entries[i].IsFolder
		}
		return local.NaturalLess(entries[i].Name, entries[j].Name)
	})
	return entries, nil
}

type progressReader struct {
	r          io.Reader
	total      int64
	read       int64
	lastPct    int
	onProgress func(int)
}

func (p *progressReader) Read(buf []byte) (int, error) {
	n, err := p.r.Read(buf)
	if n > 0 {
		p.read += int64(n)
		if p.onProgress != nil && p.total > 0 {
			pct := int((p.read * 100) / p.total)
			if pct > 100 {
				pct = 100
			}
			if pct != p.lastPct && (pct-p.lastPct >= 3 || pct == 100) {
				p.lastPct = pct
				p.onProgress(pct)
			}
		}
	}
	return n, err
}

// DownloadToCache downloads a Drive file (cbz/zip/pdf/image) into the offline cache and returns its local path.
func (c *Client) DownloadToCache(ctx context.Context, fileID, format string) (string, error) {
	return c.DownloadToCacheWithProgress(ctx, fileID, format, nil)
}

// DownloadToCacheWithProgress downloads a Drive file to cache while reporting download percentage (0..100).
func (c *Client) DownloadToCacheWithProgress(ctx context.Context, fileID, format string, onProgress func(int)) (string, error) {
	ext := "." + format
	if format == "" || format == "image" {
		ext = ".img"
	}
	if path, ok := c.cache.Exists("gdrive", fileID, ext); ok {
		if onProgress != nil {
			onProgress(100)
		}
		return path, nil
	}

	token, err := c.ensureAccessToken(ctx)
	if err != nil {
		return "", err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, fmt.Sprintf("%s/files/%s?alt=media", driveAPIBase, url.PathEscape(fileID)), nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("Authorization", "Bearer "+token)

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("Drive download HTTP %d", resp.StatusCode)
	}
	var src io.Reader = resp.Body
	if onProgress != nil {
		onProgress(1)
		src = &progressReader{r: resp.Body, total: resp.ContentLength, onProgress: onProgress}
	}
	return c.cache.WriteStream("gdrive", fileID, ext, src)
}

// FindCoverURL looks for a cover image or PDF thumbnail inside a Drive entry (fast, no archive download).
func (c *Client) FindCoverURL(ctx context.Context, entry models.DriveEntry) string {
	if entry.ThumbnailURL != "" && !entry.IsFolder {
		return "/media/proxy?url=" + url.QueryEscape(entry.ThumbnailURL)
	}
	if entry.Format == "image" {
		return fmt.Sprintf("/media/gdrive?fileId=%s&format=image", url.QueryEscape(entry.ID))
	}
	if !entry.IsFolder {
		if cached, ok := c.cache.Exists("gdrive", entry.ID, "."+entry.Format); ok && (entry.Format == "cbz" || entry.Format == "zip") {
			if pages, err := local.GetLocalPages(cached, entry.Format); err == nil && len(pages) > 0 {
				return pages[0].URL
			}
		}
		return ""
	}
	// Check first level of folder for an image or thumbnail
	children, err := c.ListFolder(ctx, entry.ID)
	if err != nil {
		return ""
	}
	for _, ch := range children {
		if ch.Format == "image" {
			return fmt.Sprintf("/media/gdrive?fileId=%s&format=image", url.QueryEscape(ch.ID))
		}
		if ch.ThumbnailURL != "" {
			return "/media/proxy?url=" + url.QueryEscape(ch.ThumbnailURL)
		}
	}
	// Check first subfolder
	for _, ch := range children {
		if ch.IsFolder {
			sub, err := c.ListFolder(ctx, ch.ID)
			if err != nil {
				continue
			}
			for _, s := range sub {
				if s.Format == "image" {
					return fmt.Sprintf("/media/gdrive?fileId=%s&format=image", url.QueryEscape(s.ID))
				}
				if s.ThumbnailURL != "" {
					return "/media/proxy?url=" + url.QueryEscape(s.ThumbnailURL)
				}
			}
			break
		}
	}
	return ""
}

// GetPages returns pages for a Google Drive file (cbz/zip/pdf) or folder of images, caching offline automatically.
func (c *Client) GetPages(ctx context.Context, fileID, format string) ([]models.Page, error) {
	if format == "folder" {
		entries, err := c.ListFolder(ctx, fileID)
		if err != nil {
			return nil, err
		}
		pages := []models.Page{}
		idx := 0
		for _, e := range entries {
			if e.Format == "image" {
				pages = append(pages, models.Page{
					Index:  idx,
					URL:    fmt.Sprintf("/media/gdrive?fileId=%s&format=image", url.QueryEscape(e.ID)),
					Format: "image",
					Name:   e.Name,
				})
				idx++
			}
		}
		return pages, nil
	}

	if format == "image" {
		return []models.Page{{
			Index:  0,
			URL:    fmt.Sprintf("/media/gdrive?fileId=%s&format=image", url.QueryEscape(fileID)),
			Format: "image",
			Name:   "Página 1",
		}}, nil
	}

	cachedPath, err := c.DownloadToCache(ctx, fileID, format)
	if err != nil {
		return nil, err
	}
	return local.GetLocalPages(cachedPath, format)
}

func (c *Client) findSyncFileID(ctx context.Context, token string) (string, error) {
	q := url.Values{}
	q.Set("q", fmt.Sprintf("name = '%s' and trashed = false", syncFileName))
	q.Set("fields", "files(id)")
	q.Set("pageSize", "1")
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, driveAPIBase+"/files?"+q.Encode(), nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := c.httpClient.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("Drive sync search HTTP %d", resp.StatusCode)
	}
	var out struct {
		Files []struct {
			ID string `json:"id"`
		} `json:"files"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&out); err != nil {
		return "", err
	}
	if len(out.Files) == 0 {
		return "", nil
	}
	return out.Files[0].ID, nil
}

// ReadSyncJSON fetches ink-sync.json from Google Drive if present.
func (c *Client) ReadSyncJSON(ctx context.Context) (string, error) {
	token, err := c.ensureAccessToken(ctx)
	if err != nil {
		return "", err
	}
	fileID, err := c.findSyncFileID(ctx, token)
	if err != nil || fileID == "" {
		return "", err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, fmt.Sprintf("%s/files/%s?alt=media", driveAPIBase, url.PathEscape(fileID)), nil)
	if err != nil {
		return "", err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	resp, err := c.httpClient.Do(req)
	if err != nil {
		return "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return "", fmt.Errorf("Drive sync read HTTP %d", resp.StatusCode)
	}
	data, err := io.ReadAll(resp.Body)
	return string(data), err
}

// WriteSyncJSON creates or updates ink-sync.json in Google Drive.
func (c *Client) WriteSyncJSON(ctx context.Context, payload string) error {
	token, err := c.ensureAccessToken(ctx)
	if err != nil {
		return err
	}
	fileID, err := c.findSyncFileID(ctx, token)
	if err != nil {
		return err
	}
	if fileID != "" {
		req, err := http.NewRequestWithContext(ctx, http.MethodPatch, fmt.Sprintf("%s/files/%s?uploadType=media", driveUploadBase, url.PathEscape(fileID)), strings.NewReader(payload))
		if err != nil {
			return err
		}
		req.Header.Set("Authorization", "Bearer "+token)
		req.Header.Set("Content-Type", "application/json")
		resp, err := c.httpClient.Do(req)
		if err != nil {
			return err
		}
		defer resp.Body.Close()
		if resp.StatusCode < 200 || resp.StatusCode >= 300 {
			return fmt.Errorf("Drive sync update HTTP %d", resp.StatusCode)
		}
		return nil
	}

	boundary := "ink_sync_boundary_7f9a"
	body := fmt.Sprintf("--%s\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n{\"name\":\"%s\",\"mimeType\":\"application/json\"}\r\n--%s\r\nContent-Type: application/json\r\n\r\n%s\r\n--%s--",
		boundary, syncFileName, boundary, payload, boundary)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, driveUploadBase+"/files?uploadType=multipart", strings.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+token)
	req.Header.Set("Content-Type", "multipart/related; boundary="+boundary)
	resp, err := c.httpClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return fmt.Errorf("Drive sync create HTTP %d", resp.StatusCode)
	}
	return nil
}
