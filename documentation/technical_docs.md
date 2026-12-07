# mijery-media — Technical documentation

The shared image service for MIJERY products. It stores originals, generates resized webp
variants with **libvips**, and serves them. Chronicles (API, reader app, Studio) never stores
bytes itself: it stores an **asset id** and lets this service deliver the pixels.

> Companion docs: [`api_specs.md`](./api_specs.md), [`runbooks.md`](./runbooks.md), and the
> repo's `README.md` (migration notes from Cloudinary).

---

## 1. Runtime shape

| Item | Value |
|---|---|
| Language / runtime | Java 21, Spring Boot 3.5.0 |
| HTTP port | `${PORT:8090}` |
| Database | PostgreSQL, default `mijery_media` |
| Schema | Liquibase (`001-media-schema`, `002-tenant-storage`) |
| Image engine | **libvips** (`MIJERY_MEDIA_VIPS_BIN`, default `vips` on `PATH`) |
| Storage | `${MIJERY_MEDIA_STORAGE_DIR:./media-storage}` + `${MIJERY_MEDIA_LOGO_DIR:./logo-storage}` |
| Sessions | none (stateless) |
| Asset kinds | `IMAGE` / `AUDIO` / `VIDEO` exist in the schema (`media_asset.kind`); the current upload endpoint produces `IMAGE` (webp variants) only |
| UI | **none** — anything outside `/media`, `/logo`, `/api` is denied |

## 2. Security model

Three zones, one filter (`ServiceTokenFilter`):

| Zone | Access | Used by |
|---|---|---|
| `GET /media/**`, `GET /logo/**` | public | browsers, `<img>` tags |
| `/api/**` | shared service token `X-Mijery-Service-Token` (grants role `SERVICE`; disabled only while the token is unset, dev) | chronicles-api, mijery-sso |
| everything else | `denyAll()` | nobody — this service has no UI |

The shared token is `MIJERY_MEDIA_SERVICE_TOKEN`, configured identically here and in every
caller. Uploading is therefore impossible from a browser: an attacker needs the token, not
just an account.

**Protected assets are still served through a signed URL**: `/media/{assetId}/{filename}`
verifies `md5` + `expires` for an asset whose visibility is `PROTECTED`
(`SignedUrlService`, TTL `MIJERY_MEDIA_SIGNED_URL_TTL`, default 600 s).

## 3. Storage layout

Everything is tenant-scoped by the OAuth **client id**, slugified once by `TenantPaths`:

```
media-storage/
  mdg_chronicles/
    originals/<assetId>.<ext>            (re-encoded by libvips; EXIF stripped)
    variants/<assetId>/320.webp  640.webp  1080.webp  1600.webp
    variants/<assetId>/<w>-wm.webp       (only for PROTECTED assets with a product logo)
logo-storage/
  mdg_chronicles/
    logo.webp        (normalized product logo, longest side ≤ 512 px)
    watermark.webp   (logo composited at MIJERY_MEDIA_WATERMARK_OPACITY, used for -wm variants)
```

`TenantPaths.slug()` is the only place a client id becomes a filesystem segment. It is
**strict**: `[A-Za-z0-9._~-]{1,100}`, lower-cased, non-alphanumerics collapsed to `_`, then
re-validated against `[a-z0-9_]{1,64}`. Anything that could escape the storage root **throws**
rather than being silently sanitised. `client_id` is the stable key (it cannot be renamed once
registered), so the directory is stable too.

> This is why images are *not* readable across products: an asset lives under its owning
> client's directory, and the signed URL / token checks are scoped to that client. Sharing one
> asset between chronicles-front and Chronicle Studio is only possible if both are the **same**
> client — otherwise the bytes are uploaded twice.

## 4. Upload pipeline

```
POST /api/assets (multipart: file, ownerSub, clientId, visibility; service token)
   ├─ tenant check     clientId → TenantPaths.slug() (fails closed → 400)
   ├─ size check       ≤ MIJERY_MEDIA_MAX_UPLOAD_BYTES (10 MB) → 413
   ├─ mime allow-list  image/jpeg|png|webp|gif → 400 otherwise
   ├─ store original   media-storage/<slug>/originals/<assetId>.<ext>
   ├─ ImageProcessingService (libvips) re-encodes; for each width in 320,640,1080,1600 → <w>.webp
   │     (never upscales pixels, but a file is written for every configured width)
   ├─ row in `media_asset` (id, owner_sub, client_id, kind=IMAGE, visibility, original_key,
   │                        mime, bytes, sha-256 hash, status) + one `media_variant` row per width
   └─ status PENDING → READY; a failed upload deletes the partial file and row
```

Deleting an asset (`DELETE /api/assets/{id}`) removes the row **and** every file for it. This
is irreversible — chronicles-api calls it when a panel or chapter is deleted, which is why
those actions are behind a confirmation.

## 5. Variants and why widths are fixed

Callers may request **only** 320 / 640 / 1080 / 1600. Any other width 404s — the files simply
do not exist. Clients snap requests to the nearest generated width (`resolveVariantWidth`).
This keeps storage predictable and makes caching trivial (`Cache-Control: immutable`, one
year), at the cost of occasionally serving a larger image than strictly needed.

`Content-Type` is derived from the **requested variant**, not the original upload: a JPEG
uploaded as `original.jpg` is served as `image/webp` at `1080.webp`. Serving the original mime
next to `X-Content-Type-Options: nosniff` used to make strict clients reject the response.

## 6. Watermarking

`-wm` variants exist **only** for `PROTECTED` assets **and** only when the owning product has
an uploaded logo (`/api/products/{clientId}/logo`). They are composited at
`MIJERY_MEDIA_WATERMARK_OPACITY` (default 35). Chronicles uploads as `PUBLIC` on purpose: the
reader app's theft deterrence is a DOM watermark, and requesting a `-wm` file that was never
generated is a 404.

## 7. Operations notes

- **Backups are file-system level.** `pg_dump` restores metadata, not images. Back up
  `media-storage/` and `logo-storage/` together with the database; a restore where they
  disagree produces 404s for rows that exist.
- **libvips must be installed** on the host/container (`vips --version`). Without it uploads
  fail at the processing step (the original is still written, so a retry can succeed once the
  binary exists).
- `nginx-media.conf` is provided for deployments that front `/media` with nginx; in that
  topology the app's own limits still apply to uploads.
- The service is stateless: it can be scaled horizontally **only** with shared storage (the
  directory must be a network volume), otherwise a variant generated on pod A is missing on
  pod B.

## 8. Known constraints

| Constraint | Why |
|---|---|
| Fixed variant widths | adding one requires regenerating existing assets |
| Tenant-scoped paths | cross-product sharing needs the same client id |
| `denyAll()` default | adding a UI here means adding a routing + auth story, not just a controller |
| Signed URLs | PROTECTED assets are unshareable without re-signing; PUBLIC ones are permanently public |
| Deletion is irreversible | no soft delete / trash |
