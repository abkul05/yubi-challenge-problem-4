import type { CSSProperties } from "react";
import { dismissToast, useToasts } from "../../lib/toast";
import { IconAlert, IconCheck, IconClose } from "./Icons";

export function ToastViewport() {
  const list = useToasts();
  return (
    <div className="toasts" aria-live="polite" aria-atomic="true">
      {list.map((t) => (
        <div
          key={t.id}
          className={`toast ${t.kind === "error" ? "err" : ""}`}
          role={t.kind === "error" ? "alert" : "status"}
          style={{ "--toast-ms": `${t.durationMs}ms` } as CSSProperties}
        >
          <span className="toast-ico" aria-hidden="true">
            {t.kind === "error" ? <IconAlert size={14} /> : <IconCheck size={14} />}
          </span>
          <div className="grow toast-body">
            {t.kind === "error" && <div className="toast-kind">Error</div>}
            <div className="break">{t.text}</div>
          </div>
          <button type="button" className="btn ghost sm icon toast-close" aria-label="Dismiss notification" onClick={() => dismissToast(t.id)}>
            <IconClose size={12} />
          </button>
          <span className="toast-bar" aria-hidden="true" />
        </div>
      ))}
    </div>
  );
}
