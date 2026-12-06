import { useEffect, useState } from "react";
import { api, useApi } from "../api/client";
import type { ActionName } from "../api/types";
import { Button, Card, SearchInput, StaleNote, Toggle, VerdictFilter } from "../components/ui";
import { fmtClock, fmtInt } from "../lib/format";
import { useDebounced } from "../lib/hooks";
import { RecentTable } from "./Overview";

const LIMIT = 200;

const hashQuery = () => new URLSearchParams(window.location.hash.split("?")[1] ?? "").get("q") ?? "";

export function Calls({ openCall }: { openCall: (id: string) => void }) {
  const [action, setAction] = useState<ActionName | "">("");
  // The top bar's search opens this page as #/calls?q=…
  const [search, setSearch] = useState(hashQuery);
  useEffect(() => {
    const on = () => setSearch(hashQuery());
    window.addEventListener("hashchange", on);
    return () => window.removeEventListener("hashchange", on);
  }, []);
  const [live, setLive] = useState(true);
  const q = useDebounced(search.trim(), 250);
  const res = useApi(() => api.recent(LIMIT, action, q), [action, q, live], live ? 2500 : undefined);

  return (
    <>
      <div className="toolbar">
        <VerdictFilter value={action} onChange={setAction} />
        <span className="grow" />
        <SearchInput value={search} onChange={setSearch} placeholder="Call, agent or category" label="Search calls" width={260} />
        <Toggle checked={live} onChange={setLive} label="Live refresh" title="Refresh every 2.5 s" />
        {!live && (
          <Button size="sm" onClick={() => void res.reload()} loading={res.loading}>
            Refresh
          </Button>
        )}
      </div>

      {res.data && <StaleNote error={res.error} updatedAt={res.updatedAt} />}

      <Card
        title="Audited calls"
        sub={
          res.data
            ? `${fmtInt(res.data.length)} shown${res.data.length === LIMIT ? ` (most recent ${LIMIT})` : ""} · ${live ? "live" : `paused at ${fmtClock(res.updatedAt)}`}`
            : undefined
        }
        flush
      >
        <RecentTable
          rows={res.data}
          loading={res.loading}
          error={res.data ? null : res.error}
          openCall={openCall}
          maxHeight="calc(100vh - 260px)"
          emptyHint={action || q ? "No call matches this filter." : undefined}
        />
      </Card>
    </>
  );
}
