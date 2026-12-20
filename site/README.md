# hearthfit.app — Static Showcase Site

A pure static, zero-tracker, zero-server marketing & interactive showcase website for **Hearth Fit**, styled with the **Blue Steel** brand identity (`design/brand/`).

- **Zero analytics, zero cookies, zero external CDNs** (strict CSP `default-src 'self'`).
- **Lean Cloudflare Workers Static Assets** (~9.5 MB total, largest file ~1.0 MB, well under Cloudflare's 25 MiB per-file limit).
- **Reproducible asset sync** via `site/sync-assets.py`, copying curated brand artwork, simulator captures, 6 offline 3D exercise demos (both camera angles + exact 55-point landmark paths from `HearthFit/Motion/ExerciseGuides.json`), and parsing all **15 equipment items** and **58 exercises** straight from Swift source files (`Equipment.swift` and `Exercises.swift`).

## Local Preview

```sh
cd site
npm run sync            # rebuild site/public/assets/ from repo sources
npm run preview:local   # serves site/public/ at http://127.0.0.1:8788
```

Or preview with Wrangler's local Cloudflare runtime (honors `_headers` and `404.html`):

```sh
cd site
npm run dev
```

## Cloudflare Deployment & `hearthfit.app` DNS Wiring

`site/wrangler.jsonc` configures **Cloudflare Workers Static Assets** with custom domain routes for both `hearthfit.app` and `www.hearthfit.app`.

### 1. Authenticate Wrangler (one-time)

```sh
npx wrangler login
npx wrangler whoami
```

### 2. Ensure `hearthfit.app` is added as a zone in Cloudflare

In the Cloudflare Dashboard:
1. Verify `hearthfit.app` appears under your account and its nameservers point to Cloudflare (status: **Active**).
2. Remove any conflicting placeholder `A`/`AAAA`/`CNAME` records on `@` or `www` if Cloudflare prompts during custom domain binding. (Workers Custom Domains automatically manage the proxied DNS records and Universal SSL certificate.)

### 3. Dry-run & Preview

```sh
cd site
npm run deploy:dry-run   # validate config & asset bundle locally (no auth needed)
npm run deploy:preview   # upload a preview version without touching production traffic
```

### 4. Production Deploy

```sh
cd site
npm run deploy           # syncs assets, verifies auth, deploys to hearthfit.app
```

> **Note:** If you prefer deploying `www.hearthfit.app` as a 301 redirect to `https://hearthfit.app`, add a Cloudflare **Redirect Rule** (or use Cloudflare Pages with `public/_redirects`).
> All security headers and immutable media caching rules live in `public/_headers`.
