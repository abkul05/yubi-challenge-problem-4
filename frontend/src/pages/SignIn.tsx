import { useEffect, useRef, useState, type FormEvent } from "react";
import { BrandMark, Button, IconArrowRight } from "../components/ui";
import { PixelScene } from "../landing/PixelScene";

/**
 * Demo sign-in in front of the console. It asks for a display name only: there
 * is no password, because nothing here is checked. The API stays open and is
 * where any real access control must live (DESIGN.md §23).
 */
export function SignIn({ onSignIn, onBack }: { onSignIn: (name: string) => void; onBack: () => void }) {
  const [name, setName] = useState("");
  const [error, setError] = useState<string | null>(null);
  const input = useRef<HTMLInputElement>(null);

  useEffect(() => {
    input.current?.focus();
  }, []);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const v = name.trim();
    if (!v) {
      setError("Enter the name to show in the console.");
      input.current?.focus();
      return;
    }
    onSignIn(v);
  };

  return (
    <div className="signin">
      <PixelScene variant="hero" className="signin-art">
        <div className="signin-art-in">
          <a className="signin-brand" href="#/">
            <span className="brand-mark">
              <BrandMark />
            </span>
            VACHAN
          </a>
          <div className="signin-art-copy">
            <h2>The operator console</h2>
            <p>Live verdicts, call traces, agent breakers, the audit ledger and the policy, in one place.</p>
          </div>
        </div>
      </PixelScene>

      <main className="signin-main" id="main">
        <form className="signin-form" onSubmit={submit} noValidate aria-describedby="signin-note">
          <a className="signin-brand mobile-only" href="#/">
            <span className="brand-mark">
              <BrandMark />
            </span>
            VACHAN
          </a>
          <h1>Log in</h1>
          <p className="signin-lede">Sign in to open the VACHAN console.</p>

          <label className="field">
            <span className="field-label">
              <span>Your name</span>
            </span>
            <input
              ref={input}
              className={`input signin-input ${error ? "is-invalid" : ""}`}
              value={name}
              onChange={(e) => {
                setName(e.target.value);
                if (error) setError(null);
              }}
              autoComplete="name"
              maxLength={40}
              placeholder="e.g. Priya Shah"
              aria-invalid={error ? true : undefined}
              aria-describedby={error ? "signin-err" : undefined}
            />
            {error && (
              <span className="field-error" id="signin-err" role="alert">
                {error}
              </span>
            )}
          </label>

          <Button variant="primary" type="submit" className="signin-submit">
            Log in <IconArrowRight size={14} />
          </Button>

          <p className="signin-note" id="signin-note">
            <b>Demo sign-in.</b> It only sets the name shown in the console, in this browser. It is not access control: the API itself is open, as
            DESIGN.md §23 explains.
          </p>

          <button type="button" className="link-btn signin-back" onClick={onBack}>
            ← Back to the website
          </button>
        </form>
      </main>
    </div>
  );
}
