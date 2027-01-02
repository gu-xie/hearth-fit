// One browser-local report. Never serialize a Worker response, credential,
// device name, or progress counters into this store. A matching authenticated
// response is required to load it, including after reload and in a new tab.
export const SNAPSHOT_JS = `
  function rememberDetail(details, entry) {
    return [entry,...details.filter(d=>d.id!==entry.id)].slice(0,8);
  }
  function snapshot(scope, candidate, valid = () => true, detail) {
    if (!window.indexedDB) return Promise.resolve();
    return new Promise(resolve => {
      const open = indexedDB.open("hearth-dashboard", 1);
      open.onupgradeneeded = () => open.result.createObjectStore("snapshots");
      open.onerror = () => resolve();
      open.onsuccess = () => {
        const db = open.result;
        const tx = db.transaction("snapshots", "readwrite");
        const store = tx.objectStore("snapshots");
        let result;
        tx.oncomplete = () => resolve(result);
        tx.onabort = () => resolve();
        db.close();
        const get = store.get("latest");
        get.onsuccess = () => {
          if (!valid()) return;
          const old = get.result;
          if (!scope) { store.clear(); return; }
          if (old?.scope === scope) result = old;
          else if (old) store.clear();
          // Append only to an already authenticated matching snapshot.
          // A late detail cannot recreate storage after logout.
          if (detail && result?.report.kind==="overview" &&
              result.report.canonical?.version===detail.version && result.report.vault_revision===detail.revision && result.report.through===detail.through) {
            result.report.details = rememberDetail(result.report.details,detail.entry);
            store.put(result,"latest");
          }
          // Compare and replace in the same transaction across all tabs.
          // V1 has its own monotonic sequence, independent of legacy dedupe.
          // A delayed response from an old tab must never undo the migration.
          const version=candidate?.report.canonical?.version ?? 0;
          const prior=result?.report.canonical?.version ?? 0;
          const revision=candidate?.report.vault_revision;
          const previous=result?.report.vault_revision;
          if (candidate && (!result || version>prior || (version===prior &&
              (revision>previous || (!version && revision===previous && candidate.synced>result.synced))))) {
            result = { scope, synced:candidate.synced, report:candidate.report };
            store.put(result,"latest");
          }
        };
      };
    }).catch(() => undefined); // Storage disabled or full: keep the open view.
  }
`;
