import { Component, useState, type ErrorInfo, type ReactNode } from "react";
import { copyText } from "./common";

// Row 31 (G7): if a screen fails to draw, only that screen is replaced; the player bar (outside this
// boundary) keeps working, so audio that is playing still has its controls.

interface Props {
  /** Changes when the screen changes (its address), which clears the error. */
  resetKey: string;
  onHome: () => void;
  /** The label of the button that leaves the broken screen. */
  homeLabel?: string;
  children: ReactNode;
}
interface State {
  error: Error | null;
  stack: string | null;
  key: string;
}

export class ScreenErrorBoundary extends Component<Props, State> {
  state: State = { error: null, stack: null, key: this.props.resetKey };

  static getDerivedStateFromError(error: unknown): Partial<State> {
    return { error: error instanceof Error ? error : new Error(String(error)) };
  }

  static getDerivedStateFromProps(props: Props, state: State): Partial<State> | null {
    // Another screen opened (Back, a link, a typed address): try drawing again.
    if (props.resetKey !== state.key) return { key: props.resetKey, error: null, stack: null };
    return null;
  }

  componentDidCatch(error: unknown, info: ErrorInfo) {
    this.setState({ stack: info.componentStack ?? null });
    console.error("Screen failed to draw", error);
  }

  render() {
    if (!this.state.error) return this.props.children;
    return <ErrorScreen error={this.state.error} componentStack={this.state.stack} where={this.props.resetKey} onRetry={() => this.setState({ error: null, stack: null })} onHome={this.props.onHome} homeLabel={this.props.homeLabel ?? "Library"} />;
  }
}

export function errorDetails(error: Error, componentStack: string | null, where: string): string {
  return [
    `Earshot web: this screen failed to draw`,
    `When: ${new Date().toISOString()}`,
    `Screen: ${where}`,
    `Browser: ${navigator.userAgent}`,
    "",
    `${error.name}: ${error.message}`,
    error.stack ?? "",
    componentStack ? `\nComponents:${componentStack}` : "",
  ]
    .join("\n")
    .trim();
}

function ErrorScreen({ error, componentStack, where, onRetry, onHome, homeLabel }: { error: Error; componentStack: string | null; where: string; onRetry: () => void; onHome: () => void; homeLabel: string }) {
  const [copied, setCopied] = useState(false);
  const details = errorDetails(error, componentStack, where);
  return (
    <div className="screen-error" role="alert">
      <div className="sheet-title">This screen couldn't be shown</div>
      <p className="muted">
        Something went wrong while drawing it.{homeLabel === "Library" ? " The player below still works." : ""} Copy the details to send them, then try again.
      </p>
      <pre className="screen-error-details">{details}</pre>
      <div className="actions">
        <button
          className="primary"
          onClick={() => {
            void copyText(details).then(() => {
              setCopied(true);
              window.setTimeout(() => setCopied(false), 2000);
            });
          }}
        >
          {copied ? "Copied" : "Copy details"}
        </button>
        <button onClick={onRetry}>Try again</button>
        <button onClick={onHome}>{homeLabel}</button>
      </div>
    </div>
  );
}
