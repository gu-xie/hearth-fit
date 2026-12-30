interface SourceMarkProps {
  source: "apple" | "fitbit" | "unified";
  label?: string;
}

export function SourceMark({ source, label }: SourceMarkProps) {
  if (source === "apple") {
    return (
      <span className="pill apple">
        <svg width="10" height="10" viewBox="0 0 10 10" aria-hidden="true">
          <circle cx="5" cy="5" r="4" fill="currentColor" />
        </svg>
        {label ?? "Apple Watch"}
      </span>
    );
  }
  if (source === "fitbit") {
    return (
      <span className="pill fitbit">
        <svg width="10" height="10" viewBox="0 0 10 10" aria-hidden="true">
          <polygon points="5,0.5 9.5,5 5,9.5 0.5,5" fill="currentColor" />
        </svg>
        {label ?? "Fitbit Air"}
      </span>
    );
  }
  return <span className="pill">{label ?? "Unified"}</span>;
}
