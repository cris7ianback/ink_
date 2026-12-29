# Guía para publicar Ink en Google Play Console

## 1. Configuración de firma (solo una vez)

Google Play exige que el archivo `.aab` esté firmado con tu **Upload Keystore**.

### Paso A — Generar tu keystore (si aún no tienes uno para Ink)
Puedes generarlo en cualquier PC con Java o directamente desde una terminal con `keytool`:
```bash
keytool -genkey -v -keystore ink-upload.jks -keyalg RSA -keysize 2048 -validity 10000 -alias ink
```
*(Guarda `ink-upload.jks` y tus contraseñas en un lugar seguro — nunca lo subas al repositorio).*

Luego conviértelo a Base64 (en PowerShell):
```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("ink-upload.jks")) | Set-Clipboard
```

### Paso B — Agregar los 4 Secrets en GitHub
En **GitHub → Settings → Secrets and variables → Actions → New repository secret**:
- `ANDROID_KEYSTORE_BASE64`: el texto Base64 de `ink-upload.jks`
- `ANDROID_KEYSTORE_PASSWORD`: la contraseña del keystore
- `ANDROID_KEY_ALIAS`: `ink`
- `ANDROID_KEY_PASSWORD`: la contraseña de la clave

### Paso C — Generar el `.aab` firmado
1. Ve a **GitHub → Actions → Play Store Release (.aab) → Run workflow**.
2. Ingresa `version_code` (ej. `1`, sube +1 en cada subida a Play Console) y `version_name` (ej. `1.0.0`).
3. Descarga el artifact **`ink-play-store-aab`** y sube el archivo `.aab` a **Play Console → Prueba cerrada / Producción**.

---

## 2. Política de privacidad (GitHub Pages)

1. En tu repo de GitHub ve a **Settings → Pages**.
2. Source: **Deploy from a branch** → rama `main` → carpeta **`/docs`** → **Save**.
3. Tu URL lista para Play Console será:
   `https://cris7ianback.github.io/ink_/privacy-policy.html`

---

## 3. Ficha de Google Play Store (listo para copiar)

- **Nombre de la app**: `Ink — Lector de Mangas y Cómics`
- **Application ID**: `com.cris7ianback.ink`
- **Categoría**: `Cómics` (o `Libros y obras de consulta`)
- **Descripción corta (máx. 80 caracteres)**:
  > Lector minimalista de mangas y cómics: local, Google Drive, OPDS, CBZ y PDF.
- **Descripción larga**:
  > Ink es un lector minimalista de mangas y cómics diseñado para una lectura limpia y sin distracciones, en modo oscuro y claro.
  >
  > Características principales:
  > • Modos de lectura flexibles: Cascada (Webtoon), Página a página japonés (RTL) y occidental (LTR).
  > • Zoom fluido con gestos de pellizco y doble toque, además de guardado automático del progreso por capítulo.
  > • Biblioteca local: lee carpetas de imágenes, archivos .cbz, .zip y .pdf directamente desde tu dispositivo.
  > • Conector de Google Drive: navega tus carpetas y guarda capítulos en caché para leer sin conexión.
  > • Soporte OPDS 1.2: conéctate a tu propio servidor de Komga, Kavita o Calibre-Web.
  > • 100% privado: sin anuncios, sin rastreadores y todo tu progreso se guarda localmente.

## 4. Seguridad de datos (Data Safety en Play Console)
- **¿Recopila o comparte datos de usuarios?**: **No** (todos los datos de lectura, biblioteca y tokens se guardan localmente en el dispositivo).
- **¿Contiene anuncios?**: **No**.
- **Acceso a la app**: Acceso completo sin credenciales obligatorias (la biblioteca local funciona sin iniciar sesión).
