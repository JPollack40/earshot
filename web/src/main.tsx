import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { App } from "./App";
import { ScreenErrorBoundary } from "./screens/ErrorBoundary";
import "@fontsource-variable/inter";
import "@fontsource-variable/sora";
import "./styles.css";
import "./glow.css";
import "./browse.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    {/* Row 31 (G7): last resort if the player bar or the frame itself fails (screens have their own). */}
    <ScreenErrorBoundary resetKey="app" onHome={() => location.reload()} homeLabel="Reload">
      <App />
    </ScreenErrorBoundary>
  </StrictMode>,
);
