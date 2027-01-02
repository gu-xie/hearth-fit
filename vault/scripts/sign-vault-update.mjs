// Sign only after the archived candidate passes the isolated upgrade gate.
// A 32-byte Ed25519 seed (base64) arrives exclusively on stdin.
import { createHash, createPrivateKey, createPublicKey, sign } from "node:crypto";
import { execFileSync } from "node:child_process";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import { basename, join, resolve } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const version = readFileSync(join(root, "vault/Cargo.toml"), "utf8")
  .match(/^version = "(\d+\.\d+\.\d+)"$/m)?.[1];

export function descriptor(input, expected, tag, name, channel, archive) {
  const seed = Buffer.from(input.trim(), "base64");
  if (seed.length !== 32 || seed.toString("base64") !== input.trim()) throw Error("Invalid signing seed");
  // RFC 8410 PKCS#8 prefix for a raw Ed25519 seed. Derive the public
  // key independently, without taking any public bytes from the pin.
  const der = Buffer.concat([Buffer.from("302e020100300506032b657004220420", "hex"), seed]);
  const key = createPrivateKey({ format: "der", type: "pkcs8", key: der });
  der.fill(0);
  seed.fill(0);
  const pub = createPublicKey(key).export({ type: "spki", format: "der" });
  if (pub.subarray(-32).toString("hex") !== expected) throw Error("Wrong update signing identity");
  const hash = createHash("sha256").update(archive).digest();
  const message = Buffer.concat([Buffer.from(tag + "/" + name + "\n" + channel + "\n"), hash]);
  return Buffer.concat([sign(null, message, key), hash]);
}

function gate(archive, name) {
  const qa = join(homedir(), "Library/Caches/HearthFitQA");
  mkdirSync(qa, { recursive: true });
  const dir = mkdtempSync(join(qa, "update-"));
  // Children must never inherit the signer's stdin.
  const run = (file, ...args) => execFileSync(file, args, {
    stdio: ["ignore", "pipe", "inherit"],
    env: { ...process.env, TMPDIR: dir, PULSEBRIDGE_NO_KEYCHAIN: "1", PYTHONDONTWRITEBYTECODE: "1" },
    encoding: "utf8",
  }).trim();
  try {
    const zip = join(dir, "update.zip");
    writeFileSync(zip, archive);
    run("/usr/bin/ditto", "-x", "-k", zip, dir);
    const app = join(dir, "Hearth Fit Vault.app");
    const binary = join(app, "Contents/MacOS/pulsebridge-vault");
    run("/usr/bin/codesign", "--verify", "--deep", "--strict", "-R",
      readFileSync(join(root, "vault/crates/vault-agent/update.requirement"), "utf8").trim(), app);
    run("/usr/sbin/spctl", "-a", "-t", "execute", app);
    run("/usr/bin/xcrun", "stapler", "validate", app);
    run("/usr/bin/lipo", binary, "-verify_arch", name.slice(6, -7));
    const bundle = run("/usr/bin/plutil", "-extract", "CFBundleShortVersionString", "raw", join(app, "Contents/Info.plist"));
    if (bundle !== version || run(binary, "--smoke-test") !== "pulsebridge-vault " + version + " ok") {
      throw Error("Candidate version mismatch");
    }
    if (version === "0.2.7") {
      const counts = run("python3", join(root, "scripts/qa/canonical/release.py"), "verify", "--vault", binary);
      console.log(counts);
    }
    run("python3", join(root, "scripts/qa/verify-mac-vault-upgrade.py"),
      "--new-bin", binary, "--data-dir", join(dir, "synthetic"), "--candidate", version);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

if (process.argv[1] && pathToFileURL(resolve(process.argv[1])).href === import.meta.url) {
  const [tag, channel, path] = process.argv.slice(2);
  if (!version || tag !== "vault-v" + version || !["stable", "pre-release"].includes(channel)
      || !path || !/^macos-(arm64|x86_64)\.update$/.test(basename(path))) {
    throw Error("Expected vault-vX.Y.Z matching Cargo, stable|pre-release and a platform .update file");
  }
  const size = statSync(path).size;
  if (!size || size > 128 * 1024 * 1024) throw Error("Invalid archive size");
  const expected = readFileSync(join(root, "vault/crates/vault-agent/update.pub"), "utf8").trim();
  const archive = readFileSync(path);
  gate(archive, basename(path));
  const signature = descriptor(readFileSync(0, "utf8"), expected, tag, basename(path), channel, archive);
  writeFileSync(path + ".sig", signature, { flag: "wx" });
}
