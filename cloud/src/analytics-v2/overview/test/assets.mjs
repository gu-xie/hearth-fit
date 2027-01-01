import { build } from "esbuild";
import { fileURLToPath } from "node:url";

export async function assets() {
  const result = await build({
    stdin: {
      contents: 'export * from "./index"; export * from "../health"; export * from "../../routes/analytics-v2/workouts"; export * from "../../themeTokens"; export { STRICT_CSP } from "../../security";',
      resolveDir: fileURLToPath(new URL("../", import.meta.url)),
    },
    bundle:true,write:false,platform:"node",format:"esm",
  });
  return import("data:text/javascript;base64,"+Buffer.from(result.outputFiles[0].contents).toString("base64"));
}
