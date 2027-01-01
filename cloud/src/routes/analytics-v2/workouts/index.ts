export { WORKOUT_BRIDGE_JS } from "./bridge";
import { MODEL_JS } from "./model";
import { DETAIL_JS } from "./detail";
import { ROUTE_JS } from "./route";
import { STREAMS_JS } from "./streams";
import { LOG_JS } from "./log";

export { WORKOUTS_CSS } from "./styles";

// Append to the same-origin account script, in the shell's lexical scope.
export const WORKOUTS_JS = `
const workoutAnalytics = (() => {
${MODEL_JS}
${DETAIL_JS}
${ROUTE_JS}
${STREAMS_JS}
${LOG_JS}
return {mount, filterLog, workoutsCSV, setsCSV, renderDetail, renderSummary,
  exportLog: (rows, state) => download("hearthfit-workouts.csv", workoutsCSV(rows, state)),
  exportSets: (details, wt) => download("hearthfit-strength-sets.csv", setsCSV(details, wt))};
})();
`;
