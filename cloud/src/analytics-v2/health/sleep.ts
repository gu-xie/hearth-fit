import { SLEEP_JS } from "../../routes/sleep";
import { SLEEP_TRENDS_JS } from "../../routes/sleepTrends";

// The shared Sleep entry point belongs to the integration change. Keep the
// current panel (including date selection) and substitute only its two labels.
const trends = SLEEP_TRENDS_JS
  .replace('d.sleep ? ms(d.sleep*minute) : "No data"',
    'd.sleep ? ms(d.sleep*minute) : d.nap_ms ? "Nap only · "+ms(d.nap_ms) : "No data"')
  .replace('nap(d) ? " + "', 'd.sleep && nap(d) ? " + "')
  .replace('d.headline || (d.sleep ? "Main sleep" : "No data")',
    'd.sleep ? d.headline || "Main sleep" : d.nap_ms ? "Nap only · "+ms(d.nap_ms) : "No data"')
  .replace('d.source || (d.nap_ms ? "Other sleep" : "")',
    'd.sleep ? d.source || "" : d.nap_ms ? "No overnight sleep" : ""');

export const SLEEP_V2_JS = SLEEP_JS.replace(SLEEP_TRENDS_JS, () => trends);
