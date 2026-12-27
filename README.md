# Ink

Lector de mangas minimalista (modo oscuro/claro) para **Windows** (`Go + Wails v2 + Angular`) y **Android** (`Kotlin + Jetpack Compose + GitHub Actions`).

## Características incluidas

- **Lector completo**:
  - Modo **Cascada (Webtoon)** con scroll continuo.
  - Modo **Página a página** en dirección **RTL (Japonés)** y **LTR (Occidental)**.
  - **Zoom** (Ajustar ancho, Ajustar alto, 1:1, `Ctrl + rueda` / `+` `-` `0` en Windows, *pinch-to-zoom* y doble toque en Android).
  - **Guardado automático de progreso** (SQLite en Windows, Room en Android).
- **Biblioteca Local**:
  - Carpetas de imágenes (`.jpg`, `.png`, `.webp`, `.avif`, `.gif`) con ordenamiento natural.
  - Archivos `.cbz`, `.zip` y `.pdf` (via `pdfjs-dist` en Windows y `PdfRenderer` nativo en Android).
- **Conector Nativo de Google Drive**:
  - Navegación de carpetas en Drive y lectura directa con **caché offline** automático.
  - En Windows usa OAuth 2.0 con PKCE (configura tu `Client ID` en **Ajustes**).
- **Motor Modular de Fuentes (`MangaSource`)**:
  - **MangaDex** (API v5 oficial, multilenguaje).
  - **OPDS 1.2** (Komga, Kavita, Calibre-Web y catálogos públicos).
  - Arquitectura desacoplada (`SourceRegistry`) lista para añadir nuevas fuentes implementando `MangaSource`.

## Desarrollo Local

### Windows (`desktop/`)
```powershell
cd desktop
wails dev      # Desarrollo con hot-reload (Go + Angular)
wails build    # Compilar ejecutable en desktop/build/bin/Ink.exe
```

### Android (`android/`)
El APK se compila automáticamente en **GitHub Actions** (`.github/workflows/android-build.yml`) en cada push a `main`/`master` o manualmente desde la pestaña *Actions*.
