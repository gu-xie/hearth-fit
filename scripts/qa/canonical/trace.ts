import { readFileSync } from "node:fs";
import { isNightReport } from "../../../cloud/src/dashboardReport";

const { phone, web } = JSON.parse(readFileSync(0, "utf8"));
const selected = web.sleep_night;
if (!isNightReport(web) || web.vault_revision !== phone.vault_revision ||
    web.sleep_date !== "2027-01-01" || selected?.asleep_ms !== 28_800_000 ||
    selected?.end_ms !== Date.UTC(2027, 0, 1, 12) ||
    selected.stages.map((s: { stage: string }) => s.stage).join(",") !== "deep,core") {
  throw new Error("Web projection lost the synthetic night");
}
process.stdout.write(JSON.stringify(phone));
