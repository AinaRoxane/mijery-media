# mijery-media — API specification

- Base URL (dev): `http://localhost:8090`
- Auth: `Authorization: Bearer $MIJERY_MEDIA_SERVICE_TOKEN` on `/api/**` (role `SERVICE`);
  `/media/**` and `/logo/**` are public.
- Errors are plain HTTP status + short text (no envelope).

---

## 1. Assets — `/api/assets` (service token required)

| Method | Path | Body / params | Returns |
|---|---|---|---|
| POST | `/api/assets` | `multipart/form-data`: `file`, `clientId` (or derived from the token), optional `visibility` (`PUBLIC` \| `PROTECTED`) | `AssetUploadResponse` |
| GET | `/api/assets/{id}` | — | asset metadata (mime, width, height, bytes, visibility, created_at) |
| DELETE | `/api/assets/{id}` | — | `204`; deletes the row **and every file** |
| GET | `/api/assets/{id}/signed-url` | optional `ttl` | `{url, expires}` — for `PROTECTED` assets |

### `AssetUploadResponse`

```json
{
  "id": "d3054e9f-…",            // the asset id chronicles-api stores in its media column
  "clientId": "mdg-chronicles",
  "mime": "image/jpeg",          // the ORIGINAL upload mime
  "width": 1080, "height": 1528, // original dimensions
  "bytes": 214233,
  "visibility": "PUBLIC",
  "variants": [320, 640, 1080, 1600]
}
```

### Limits and failures

| Case | Status |
|---|---|
| file > `MIJERY_MEDIA_MAX_UPLOAD_BYTES` (10 MB) | `413` |
| mime outside `image/jpeg,image/png,image/webp,image/gif` | `415` |
| missing/invalid `clientId` (path-unsafe) | `400` |
| missing/incorrect service token | `401` / `403` |
| unknown asset id | `404` |

> The servlet multipart caps are derived from the same budget (`max-file-size` =
> `MIJERY_MEDIA_MAX_UPLOAD_BYTES`, `max-request-size` = `MIJERY_MEDIA_MAX_REQUEST_BYTES`), so
> a too-large file is rejected by the app with a message rather than by Tomcat with a blank
> 413.

## 2. Delivery — public

| Method | Path | Notes |
|---|---|---|
| GET | `/media/{assetId}/{filename}` | `filename` is `<width>.webp` (or `<width>-wm.webp`); `PUBLIC` assets need nothing else, `PROTECTED` ones require `?md5=…&expires=…` |
| GET | `/logo/{clientId}` | the product's logo (public — it appears on published content) |

Pre-generated widths: **320, 640, 1080, 1600**. Any other value is a 404 (no on-the-fly
resize). Responses carry `Cache-Control: max-age=1y, immutable` and a `Content-Type` matching
the **variant** (`image/webp`), not the original upload.

Signed URL example:

```
/media/d3054e9f-…/1080.webp?md5=9f2c…&expires=1765000000
```

## 3. Product logos — service token required for writes

| Method | Path | Notes |
|---|---|---|
| GET | `/api/products/{clientId}/logo` | metadata (exists, mime, bytes) |
| PUT | `/api/products/{clientId}/logo` | `multipart/form-data`: `file`, ≤ `MIJERY_MEDIA_MAX_LOGO_BYTES` (2 MB) |
| DELETE | `/api/products/{clientId}/logo` | removes the logo **and** stops `-wm` generation |
| GET | `/api/products/logos` | all products that have a logo |

A logo is the precondition for watermarked variants: without it, `-wm.webp` is never generated
and requesting it 404s.

## 4. Contract with chronicles-api (the only consumer today)

```
upload   : POST /api/assets  →  id            → chronicles stores the id in
                                                  posts.images[], profiles.avatar_url,
                                                  books.cover_image_url, chapter_panels.image_url
render   : <img src="{MEDIA}/media/{id}/1080.webp">
delete   : DELETE /api/assets/{id}            → called when a panel/chapter/book is deleted
signed   : GET /api/assets/{id}/signed-url    → only for PROTECTED assets
```

`chronicles-api` sets `MIJERY_MEDIA_BASE_URL` and `MIJERY_MEDIA_SERVICE_TOKEN`; the front-ends
only need `NEXT_PUBLIC_MEDIA_URL` (delivery origin, no token).
