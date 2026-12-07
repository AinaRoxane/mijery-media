# mijery-media — API specification

- Base URL (dev): `http://localhost:8090`
- Auth: `X-Mijery-Service-Token: $MIJERY_MEDIA_SERVICE_TOKEN` on `/api/**` (grants role
  `SERVICE`); if the token is unset the filter is disabled (dev only — it warns at startup).
  `/media/**` and `/logo/**` are public.
- Errors are plain HTTP status + short text (no envelope).

---

## 1. Assets — `/api/assets` (service token required)

| Method | Path | Body / params | Returns |
|---|---|---|---|
| POST | `/api/assets` | `multipart/form-data`: `file`, **`ownerSub`** (the owner's MIJERY `sub`), **`clientId`**, optional `visibility` (`PUBLIC` \| `PROTECTED`, default `PUBLIC`) | `AssetUploadResponse` |
| GET | `/api/assets/{id}` | — | asset metadata (`media_asset` row: owner_sub, client_id, kind, mime, bytes, hash, status, visibility, timestamps) |
| DELETE | `/api/assets/{id}` | — | `204`; deletes the `media_asset` row (+ its `media_variant` rows) **and every file** |
| GET | `/api/assets/{id}/signed-url` | `width` (default `1080`), `watermarked` (default `true`) | `{url, md5, expiresIn}` — signed for `PROTECTED`, a plain URL for `PUBLIC` |

### `AssetUploadResponse`

```json
{
  "assetId": "d3054e9f-…",         // store THIS id in the caller's media column
  "mime": "image/jpeg",           // the ORIGINAL upload mime
  "bytes": 214233,
  "variants": {                    // width -> relative delivery URL
    "320":  "/media/d3054e9f-…/320.webp",
    "640":  "/media/d3054e9f-…/640.webp",
    "1080": "/media/d3054e9f-…/1080.webp",
    "1600": "/media/d3054e9f-…/1600.webp"
  },
  "watermarkedVariant": null       // "/media/…/<w>-wm.webp" for a PROTECTED asset with a logo
}
```

### Limits and failures

| Case | Status |
|---|---|
| file > `MIJERY_MEDIA_MAX_UPLOAD_BYTES` (10 MB) | `413` |
| mime outside `image/jpeg,image/png,image/webp,image/gif` | `400` |
| missing/invalid `clientId` (path-unsafe) | `400` |
| missing required multipart field `ownerSub` | `400` |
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
| GET | `/api/products/logos?clientIds=a,b,…` | batch lookup (≤ 50 ids); products without a logo are omitted |

A logo is the precondition for watermarked variants: without it, `-wm.webp` is never generated
and requesting it 404s.

## 4. Contract with chronicles-api (the only consumer today)

```
upload   : POST /api/assets (ownerSub, clientId) → assetId → chronicles stores the id in
                                                  posts.image_public_ids[], profiles.avatar_asset_id,
                                                  profiles.hero_image_asset_id, book_editions.cover_image_public_id,
                                                  chapter_panels.cloudinary_public_id (legacy column names hold asset ids)
render   : <img src="{MEDIA}/media/{id}/1080.webp">
delete   : DELETE /api/assets/{id}            → called when a panel/chapter/book is deleted
signed   : GET /api/assets/{id}/signed-url    → only for PROTECTED assets
```

`chronicles-api` sets `MIJERY_MEDIA_BASE_URL` and `MIJERY_MEDIA_SERVICE_TOKEN`; the front-ends
only need `NEXT_PUBLIC_MEDIA_URL` (delivery origin, no token).
