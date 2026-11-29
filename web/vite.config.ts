import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import type { Plugin } from "vite";
import { SUPABASE_URL } from "./src/config";

// Row 31 (K1): fills the Supabase origin into index.html's Content Security Policy for builds, and
// drops the policy for the dev server (Vite's dev client and React refresh use inline scripts).
function contentSecurityPolicy(): Plugin {
  const origin = new URL(SUPABASE_URL).origin;
  const ws = origin.replace(/^https:/, "wss:");
  return {
    name: "earshot-csp",
    transformIndexHtml: {
      order: "pre",
      handler(html, ctx) {
        if (ctx.server) return html.replace(/<meta\s+http-equiv="Content-Security-Policy"[\s\S]*?\/>\s*/, "");
        return html.replaceAll("__SUPABASE_ORIGIN__", origin).replaceAll("__SUPABASE_WS__", ws);
      },
    },
  };
}

// Served by GitHub Pages at https://jpollack40.github.io/earshot/
export default defineConfig({
  base: "/earshot/",
  plugins: [react(), contentSecurityPolicy()],
  build: {
    rolldownOptions: {
      output: {
        // Phase 15: React and Supabase in their own files. Each stays cached in the browser across
        // Earshot updates (only the app's own file changes), and no single file is over 500 kB.
        codeSplitting: {
          groups: [
            { name: "react", test: /node_modules[\\/](react|react-dom|scheduler)[\\/]/ },
            { name: "supabase", test: /node_modules[\\/](@supabase|iceberg-js|tslib)[\\/]/ },
          ],
        },
      },
    },
  },
});
