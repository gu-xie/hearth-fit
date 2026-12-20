// Workers Static Assets normally returns the full file for Range requests.
// The site ships 12 short, size-checked MP4s. Safari probes them two bytes at
// a time and seeks to arbitrary positions when the demo angle changes.
export default {
  async fetch(request, env) {
    const range = request.headers.get("Range");
    if (request.method !== "GET" || !range || !new URL(request.url).pathname.endsWith(".mp4")) {
      return env.ASSETS.fetch(request);
    }

    const full = new Request(request);
    full.headers.delete("Range");
    full.headers.delete("If-Range");
    const response = await env.ASSETS.fetch(full);
    if (response.status !== 200 || response.headers.get("Content-Type")?.split(";")[0] !== "video/mp4") {
      return response;
    }

    const validator = request.headers.get("If-Range");
    if (validator && validator !== response.headers.get("ETag")) return response;
    const match = /^bytes=(\d*)-(\d*)$/i.exec(range.trim());
    // Ignore unknown units, malformed ranges and multipart requests.
    if (!match || (!match[1] && !match[2])) return response;

    const bytes = await response.arrayBuffer();
    const size = bytes.byteLength;
    const start = match[1] ? Number(match[1]) : Math.max(0, size - Number(match[2]));
    const end = match[1] && match[2] ? Math.min(size - 1, Number(match[2])) : size - 1;
    const headers = new Headers(response.headers);
    headers.set("Accept-Ranges", "bytes");
    headers.delete("Content-Length");
    if (start > end) {
      headers.set("Content-Range", "bytes */" + size);
      return new Response(null, { status: 416, headers });
    }

    headers.set("Content-Range", "bytes " + start + "-" + end + "/" + size);
    headers.set("Content-Length", String(end - start + 1));
    return new Response(bytes.slice(start, end + 1), { status: 206, headers });
  },
};
