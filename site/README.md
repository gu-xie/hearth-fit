# Hearth Fit on Cloudflare

[hearthfit.app](https://hearthfit.app/) and [www.hearthfit.app](https://www.hearthfit.app/) serve the same Cloudflare Workers Static Assets deployment, `hearthfit-app`. The home page declares the apex URL as canonical. There is no account or training data on the site.

## On this Mac

Use the locked Wrangler version. From the repository root, run the following.

```sh
cd site
npm ci
npx wrangler whoami --json
```

On a new Mac, authorize the deployment scopes once. [Wrangler's keyring setting](https://developers.cloudflare.com/workers/wrangler/commands/general/#login) stores the credential encryption key in macOS Keychain.

```sh
npx wrangler login --use-keyring --scopes account:read user:read zone:read workers_scripts:write workers_routes:write
```

## Build and deploy

```sh
npm run build
npm test
npm run dev
npm run deploy:dry-run
npm run deploy
npm run check:live
```

Stop the local development server before deploying. `deploy.sh` validates and deploys the committed contents of `public/` deterministically without rewriting tracked files. Run `npm run sync` explicitly only when intentionally regenerating brand assets, simulator captures, demos, or catalog data to commit in a PR. The local dry run checks packaging. Cloudflare also validates the asset configuration on upload.

Both [custom domains](https://developers.cloudflare.com/workers/configuration/routing/custom-domains/) are declared in `wrangler.jsonc`. Keep the zone active in the deployment account. Use a Cloudflare Redirect Rule for any future host redirect. A host-specific Pages redirect in `public/_redirects` prevents this Worker from deploying.

## Video and deployment checks

The app uses transparent HEVC movies. The site keeps 16 H.264 copies on a gray background for browser playback and shares the transparent PNG thumbnails with iOS. The sync script reuses each web movie if its source digest and background match. Rebuilding changed angles needs macOS 26 or later, the Xcode 26 toolchain and FFmpeg with libx264. See the [exercise preview guide](../design/motion/README.md) for the export steps.

The site uses static assets. Only the MP4 routes run the small media Worker first. Cloudflare [normally sends the entire asset for a byte range](https://developers.cloudflare.com/workers/static-assets/billing-and-limitations/#range-requests). Safari can request just the first two bytes and seek when changing camera angles. The Worker answers single ranges with 206 and invalid positions with 416. The deployment checks that every packaged clip is under 2 MiB before buffering it for a range response. The script has no storage, request logging or analytics.

Run `npm run check:live` to compare the deployed files and all 16 video probes on both domains. For a spot check, the last command below should report HTTP 206 and a two-byte body.

```sh
curl -I https://hearthfit.app/
curl -I https://www.hearthfit.app/
curl -I https://hearthfit.app/missing-page
curl -sS -D - -r 0-1 -o /dev/null https://hearthfit.app/assets/motion/demo-benchPress-0.mp4
```

`npm run deploy:preview` uploads a version without switching production traffic. A preview URL, if enabled on the Worker, may be public.

## Check for Cloudflare beacon injection (#151)

From `site/`, run `npm run check:beacon`. This read-only probe fetches the HTML for
`hearthfit.app` at `/`, `/privacy` and `/terms`, and `app.hearthfit.app` at `/` and
`/account` without credentials or redirects. It fails on injected beacon markup
even if CSP blocks the download. The offline tests cover the source pages and
simulated injection. Only the live check sees changes made at the edge.

### Proposed operator change (requires separate approval)

Confirm that [Web Analytics automatic injection](https://developers.cloudflare.com/web-analytics/get-started/)
covers these hosts. In the `hearthfit.app` zone, create a **Configuration Rule**
with this custom expression for all paths.

```text
http.host in {"hearthfit.app" "app.hearthfit.app"}
```

Turn on **[Disable Real User Monitoring (RUM)](https://developers.cloudflare.com/rules/configuration-rules/settings/#disable-real-user-monitoring-rum)**
(`disable_rum: true`). This overrides automatic Web Analytics injection on the
two hosts and leaves other hosts alone. Leave Access, caching and CSP unchanged.
Never allowlist the beacon or install a manual snippet.

After propagation, require five passes from the live check. In a clean signed-out
browser with cache disabled, reload each URL and check Console and Network.
Expect no beacon CSP error, no request to `static.cloudflareinsights.com` or
`/cdn-cgi/rum`, and unchanged self-only `script-src` and `connect-src`. Keep
[#151](https://github.com/gu-xie/hearth-fit/issues/151) open until verified.
