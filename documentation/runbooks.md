# mijery-media — Runbook

Operate the image service. Run everything from `~/Documents/CHRONICLES/mijery-media`.

---

## 1. Prerequisites

| Dependency | Why | Check |
|---|---|---|
| JDK 21 | pom targets 21 | `java -version` |
| PostgreSQL 14+ | asset metadata | `pg_isready` |
| **libvips** | every resize/format conversion | `vips --version` |
| Writable storage dirs | originals + variants + logos | `ls -ld media-storage logo-storage` |
| Disk headroom | originals + 4 variants each | `df -h` |

## 2. First run

```bash
createdb mijery_media
export MIJERY_MEDIA_SERVICE_TOKEN="$(openssl rand -hex 32)"   # share this with chronicles-api
mvn spring-boot:run

# expect:
#   liquibase : UPDATE SUMMARY  Run: 2
#   Tomcat started on port 8090
#   Started ... in ~8s
```

Smoke test:

```bash
TOKEN=…   # same value chronicles-api uses
curl -s -o /dev/null -w 'api-no-token:%{http_code}\n' http://localhost:8090/api/assets/x   # 401/403
curl -s -o /dev/null -w 'media-unknown:%{http_code}\n' http://localhost:8090/media/00000000-0000-0000-0000-000000000000/320.webp  # 404 (public zone)
printf 'x' > /tmp/notanimage.txt
curl -s -o /dev/null -w 'upload-bad-mime:%{http_code}\n' -X POST \
  -H "X-Mijery-Service-Token: $TOKEN" -F file=@/tmp/notanimage.txt \
  -F clientId=mdg-chronicles -F ownerSub=00000000-0000-0000-0000-000000000000 \
  http://localhost:8090/api/assets    # 400 (unsupported mime)
```

## 3. Environment

| Variable | Default | Purpose |
|---|---|---|
| `PORT` | `8090` | |
| `DB_HOST` `DB_PORT` `DB_NAME` `DB_USER` `DB_PWD` | `localhost` `5432` `mijery_media` `postgres` `postgres` | datasource |
| `MIJERY_MEDIA_STORAGE_DIR` | `./media-storage` | originals + variants |
| `MIJERY_MEDIA_LOGO_DIR` | `./logo-storage` | product logos |
| `MIJERY_MEDIA_VIPS_BIN` | `vips` | libvips binary |
| `MIJERY_MEDIA_SERVICE_TOKEN` | *(empty)* | **required in production**; shared with callers |
| `MIJERY_MEDIA_SIGNING_SECRET` | `change-me-in-production` | signs `PROTECTED` URLs |
| `MIJERY_MEDIA_SIGNED_URL_TTL` | `600` | seconds |
| `MIJERY_MEDIA_VARIANT_WIDTHS` | `320,640,1080,1600` | generated widths |
| `MIJERY_MEDIA_MAX_UPLOAD_BYTES` | `10485760` | 10 MB |
| `MIJERY_MEDIA_MAX_REQUEST_BYTES` | `12582912` | 12 MB |
| `MIJERY_MEDIA_ALLOWED_MIME_TYPES` | `image/jpeg,image/png,image/webp,image/gif` | |
| `MIJERY_MEDIA_MAX_LOGO_BYTES` | `2097152` | 2 MB |
| `MIJERY_MEDIA_WATERMARK_OPACITY` | `35` | `-wm` composite opacity |

## 4. Troubleshooting

| Symptom | Cause | Fix |
|---|---|---|
| Upload returns **413** with empty body | the servlet cap is lower than the app cap | keep `MIJERY_MEDIA_MAX_UPLOAD_BYTES` ≤ `MAX_REQUEST_BYTES`; both are env-driven |
| Upload returns **500**, no variant on disk | libvips missing or not executable | `vips --version`; install `libvips` in the image/host |
| Front shows broken images, `/media/...` is **404** | no such variant (wrong width), asset deleted, or wrong `NEXT_PUBLIC_MEDIA_URL` | request 320/640/1080/1600; check `media-storage/<tenant>/<id>/` |
| Front shows broken images, `/media/...` is **403** | `PROTECTED` asset without a valid signature | use `/api/assets/{id}/signed-url` |
| `-wm.webp` always 404 | the product has no logo, or the asset is `PUBLIC` | upload a logo (`PUT /api/products/{clientId}/logo`); Chronicles deliberately uploads PUBLIC |
| Callers get **401/403** on `/api/**` | token mismatch between this service and the caller | align `MIJERY_MEDIA_SERVICE_TOKEN` on both sides, restart both |
| Image served with the wrong `Content-Type` | old build (pre-fix) | upgrade: the mime now follows the **variant**, not the original |
| Files land in the wrong product directory | caller sends a different `clientId` | `clientId` is the OAuth client id; slugs must match what the tenant expects |
| Works on one pod, 404 on another | non-shared storage | put `media-storage/` on a shared volume |

## 5. Storage operations

### Where is an asset?

```bash
find media-storage -path "*variants/<assetId>" -type d
ls -la media-storage/*/originals/<assetId>.*
ls -la media-storage/*/variants/<assetId>/
# 320.webp  640.webp  1080.webp  1600.webp   [<w>-wm.webp …]
```

### How much space, and what is worth deleting?

```sql
SELECT pg_size_pretty(sum(bytes)::bigint) AS originals,
       count(*)                            AS media_assets
FROM media_asset;
```

Files on disk are roughly `original + Σ(variants)`. A quick disk audit:

```bash
du -sh media-storage/* | sort -h        # per tenant
find media-storage -name '*.webp' | wc -l
```

### Delete an asset (irreversible)

```bash
curl -X DELETE -H "X-Mijery-Service-Token: $TOKEN" http://localhost:8090/api/assets/<id>
```

Chronicles calls this when a panel/chapter/book is deleted. Deleting rows in `media_asset` **by
hand** orphans files: always go through the API.

## 6. Backup / restore

```bash
# both halves matter: metadata AND bytes
pg_dump -Fc mijery_media > media_$(date +%F).dump
tar czf media-files_$(date +%F).tar.gz media-storage logo-storage
```

Restore order: files **then** database (or the two can disagree, producing 404s for rows that
exist). Keep `MIJERY_MEDIA_SIGNING_SECRET` with the backup — old signed URLs only verify with
the same secret.

## 7. Restart / deploy checklist

1. `vips --version` works in the **runtime** environment (not just your shell).
2. Storage is mounted and writable; `df -h` has headroom.
3. `MIJERY_MEDIA_SERVICE_TOKEN` matches every caller; `SIGNING_SECRET` is not the default.
4. Start; confirm `Run: 2` and `Started …`.
5. Smoke: unknown `/media/...` → 404 (proves the app is up, not nginx), `/api/assets/x` without
   a token → 401/403.
6. Upload **and render** one image end-to-end from chronicles-api — an upload alone does not
   prove the read path.
