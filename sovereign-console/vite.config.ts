import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// The console is served as static files by sovereign-app in the built image, so it is built with
// a relative base and no router: one page, hash-free, loadable from any path the app mounts it on.
//
// In development it runs on its own port and proxies the API to a locally running Sovereign, which
// keeps the browser on one origin and means no CORS configuration exists anywhere in the service.
export default defineConfig({
  plugins: [react()],
  base: "./",
  build: { outDir: "dist", sourcemap: true },
  server: {
    port: 5173,
    proxy: Object.fromEntries(
      ["/policies", "/funds", "/periods", "/simulations", "/reconciliations", "/actuator"].map(
        (path) => [path, { target: process.env.SOVEREIGN_URL ?? "http://localhost:8080", changeOrigin: true }],
      ),
    ),
  },
});
